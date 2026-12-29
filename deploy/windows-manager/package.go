package main

import (
	"archive/zip"
	"bufio"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"reflect"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

type baseline struct {
	Schema   int `json:"manifestSchemaVersion"`
	Database struct {
		Min        string `json:"minimumCompatibleMigration"`
		Max        string `json:"maximumCompatibleMigration"`
		Compatible *bool  `json:"backwardCompatibleWithPreviousApplication"`
	} `json:"database"`
	Rollback struct {
		Allowed *bool  `json:"allowed"`
		Reason  string `json:"reason"`
	} `json:"applicationRollback"`
	Config struct {
		Schema int `json:"schemaVersion"`
	} `json:"configuration"`
}
type manifest struct {
	baseline
	Version string `json:"productVersion"`
	Commit  string `json:"gitCommit"`
	Built   string `json:"buildTime"`
}
type candidate struct {
	Path, Hash string
	Manifest   manifest
	Size       int64
	Files      int
}

var semver = regexp.MustCompile(`^(0|[1-9][0-9]{0,7})\.(0|[1-9][0-9]{0,7})\.(0|[1-9][0-9]{0,7})$`)
var revision = regexp.MustCompile(`^[a-fA-F0-9]{7,40}$`)
var migration = regexp.MustCompile(`^[0-9]{14}$`)

func (m manifest) matches(v, commit string) bool {
	return m.Version == v && revision.MatchString(commit) && len(m.Commit) == 40 && strings.HasPrefix(strings.ToLower(m.Commit), strings.ToLower(commit))
}
func (m manifest) dir() string { return "v" + m.Version + "-" + m.Commit[:min(8, len(m.Commit))] }
func (m manifest) valid() bool {
	_, e := time.Parse("2006-01-02T15:04:05Z", m.Built)
	return e == nil && m.Schema == 1 && semver.MatchString(m.Version) && len(m.Commit) == 40 && revision.MatchString(m.Commit) && m.Config.Schema > 0 && migration.MatchString(m.Database.Min) && migration.MatchString(m.Database.Max) && m.Database.Min <= m.Database.Max && m.Database.Compatible != nil && m.Rollback.Allowed != nil && (*m.Rollback.Allowed || strings.TrimSpace(m.Rollback.Reason) != "")
}
func readManifest(dir string) (manifest, error) {
	var m manifest
	raw, e := smallFile(filepath.Join(dir, "manifest.json"))
	if e != nil || json.Unmarshal([]byte(raw), &m) != nil || !m.valid() {
		return manifest{}, errors.New("版本清单缺失或不符合 MRR v1 规范")
	}
	return m, nil
}
func newer(a, b string) bool {
	if !semver.MatchString(a) || !semver.MatchString(b) {
		return false
	}
	x, y := strings.Split(a, "."), strings.Split(b, ".")
	for i := range x {
		p, _ := strconv.Atoi(x[i])
		q, _ := strconv.Atoi(y[i])
		if p != q {
			return p > q
		}
	}
	return false
}
func upgradeAllowed(next, current manifest) error {
	if !next.valid() || next.Config.Schema != configSchema {
		return errors.New("包配置结构与本管理器不兼容，仅接受结构版本 2")
	}
	if current.Version != "" {
		if !current.valid() || next.Config.Schema != current.Config.Schema {
			return errors.New("配置结构变化，请先按运维规程核对模板")
		}
		if !newer(next.Version, current.Version) {
			return errors.New("仅允许更高正式版本，不覆盖同版或降级")
		}
		if current.Database.Max < next.Database.Min || current.Database.Max > next.Database.Max {
			return errors.New("旧包声明的最高迁移不在新包兼容范围")
		}
	}
	return nil
}

var device = regexp.MustCompile(`(?i)^(CON|PRN|AUX|NUL|CONIN\$|CONOUT\$|COM[1-9¹²³]|LPT[1-9¹²³])$`)

func validEntry(name string) bool {
	if name == "" || len(name) > 768 || !utf8.ValidString(name) || strings.ContainsAny(name, "\\:*?\"<>|") || strings.IndexFunc(name, unicode.IsControl) >= 0 || !filepath.IsLocal(filepath.FromSlash(name)) {
		return false
	}
	for _, s := range strings.Split(name, "/") {
		head, _, _ := strings.Cut(s, ".")
		if s == "" || strings.HasSuffix(s, " ") || strings.HasSuffix(s, ".") || device.MatchString(strings.TrimSpace(head)) {
			return false
		}
	}
	return true
}

const maxArchive int64 = 3 << 30
const maxExtract int64 = 6 << 30

type emit func(string)

func extractPackage(file, dir, expected string, log emit) (candidate, error) {
	var c candidate
	f, e := os.Open(file)
	if e != nil {
		return c, errors.New("无法读取 ZIP 文件")
	}
	defer f.Close()
	stat, e := f.Stat()
	if e != nil || !stat.Mode().IsRegular() || stat.Size() <= 0 || stat.Size() > maxArchive {
		return c, errors.New("请选择不超过 3 GiB 的普通 ZIP 文件")
	}
	log("计算离线包 SHA-256")
	hash := sha256.New()
	if n, err := io.Copy(hash, io.LimitReader(f, maxArchive+1)); err != nil || n != stat.Size() {
		return c, errors.New("读取 ZIP 失败或文件已变化")
	}
	c.Hash = hex.EncodeToString(hash.Sum(nil))
	if expected != "" && expected != c.Hash {
		return c, errors.New("ZIP 已变化，请重新预检")
	}
	z, e := zip.NewReader(f, stat.Size())
	if e != nil || len(z.File) > 100000 {
		return c, errors.New("无法解读压缩包或项目过多")
	}
	root, e := os.OpenRoot(dir)
	if e != nil {
		return c, errors.New("无法打开临时目录")
	}
	defer root.Close()
	log("检查目录、文件类型及解压容量")
	sums := map[string]string{}
	seen := map[string]bool{}
	for _, item := range z.File {
		name := strings.TrimSuffix(item.Name, "/")
		key := strings.ToLower(name)
		if !validEntry(name) || seen[key] || item.Mode()&os.ModeSymlink != 0 {
			return c, errors.New("发布包包含非法路径、链接或重名项目")
		}
		seen[key] = true
		if item.FileInfo().IsDir() {
			continue
		}
		if !item.Mode().IsRegular() || item.UncompressedSize64 > 1<<30 || int64(item.UncompressedSize64)+c.Size > maxExtract {
			return c, errors.New("非法文件类型或解压容量超限")
		}
		c.Size += int64(item.UncompressedSize64)
	}
	for _, item := range z.File {
		if item.FileInfo().IsDir() {
			continue
		}
		name := item.Name
		digest, err := extractFile(root, item)
		if err != nil {
			return c, err
		}
		if name != "SHA256SUMS" {
			sums[name] = digest
		}
	}
	log("逐项比对 SHA256SUMS，核实版本与内嵌前端")
	if e = verifyFiles(dir, sums); e != nil {
		return c, e
	}
	for _, k := range []string{"manifest.json", "VERSION", "release-baseline.json", "backend/mrr-backend.jar", "frontend/index.html", "runtime/SHA256SUMS", "runtime/versions.json", "runtime/nginx/nginx.exe", "runtime/winsw/WinSW-x64.exe", "deploy/windows/install.ps1", "docs/user/index.html", "docs/internal/index.html", "release-notes.md"} {
		if _, ok := sums[k]; !ok || sums[k] == fmt.Sprintf("%x", sha256.Sum256(nil)) {
			return c, fmt.Errorf("完整 Windows 包缺少 %s 或文件为空", k)
		}
	}
	m, e := readManifest(dir)
	if e != nil {
		return c, e
	}
	v, e := smallFile(filepath.Join(dir, "VERSION"))
	if e != nil || strings.TrimSpace(v) != m.Version {
		return c, errors.New("VERSION 与清单不一致")
	}
	var base baseline
	b, e := smallFile(filepath.Join(dir, "release-baseline.json"))
	if e != nil || json.Unmarshal([]byte(b), &base) != nil || !reflect.DeepEqual(base, m.baseline) {
		return c, errors.New("清单与发布基线不一致")
	}
	if !hasFrontend(filepath.Join(dir, "backend", "mrr-backend.jar")) {
		return c, errors.New("JAR 缺少内嵌首页或静态资源")
	}
	if _, err := f.Seek(0, 0); err != nil {
		return c, errors.New("无法复核包摘要")
	}
	hash.Reset()
	if n, err := io.Copy(hash, io.LimitReader(f, maxArchive+1)); err != nil || n != stat.Size() || hex.EncodeToString(hash.Sum(nil)) != c.Hash {
		return c, errors.New("解压过程中 ZIP 已变化")
	}
	c.Manifest = m
	c.Files = len(sums)
	c.Path = file
	return c, nil
}
func extractFile(root *os.Root, item *zip.File) (string, error) {
	p := filepath.FromSlash(item.Name)
	if root.MkdirAll(filepath.Dir(p), 0700) != nil {
		return "", errors.New("无法创建解压目录")
	}
	r, e := item.Open()
	if e != nil {
		return "", errors.New("压缩条目损坏")
	}
	defer r.Close()
	out, e := root.OpenFile(p, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if e != nil {
		return "", errors.New("无法新建包内文件，请核对权限、重名及空间")
	}
	h := sha256.New()
	n, e := io.Copy(io.MultiWriter(out, h), io.LimitReader(r, int64(item.UncompressedSize64)+1))
	if out.Close() != nil || e != nil || n != int64(item.UncompressedSize64) {
		return "", errors.New("解压校验失败，请核对包与磁盘空间")
	}
	return hex.EncodeToString(h.Sum(nil)), nil
}
func verifyFiles(dir string, sums map[string]string) error {
	f, e := os.Open(filepath.Join(dir, "SHA256SUMS"))
	if e != nil {
		return errors.New("缺少 SHA256SUMS")
	}
	defer f.Close()
	lines := bufio.NewScanner(f)
	seen := map[string]bool{}
	for lines.Scan() {
		line := strings.TrimSuffix(lines.Text(), "\r")
		if len(line) < 67 || line[64] != ' ' || (line[65] != ' ' && line[65] != '*') {
			return errors.New("SHA256SUMS 格式错误")
		}
		p := line[66:]
		if seen[p] || !strings.EqualFold(line[:64], sums[p]) {
			return errors.New("文件摘要不匹配、条目缺失或重复")
		}
		seen[p] = true
	}
	if lines.Err() != nil || len(seen) == 0 || len(seen) != len(sums) {
		return errors.New("SHA256SUMS 未覆盖所有文件")
	}
	return nil
}
func hasFrontend(jar string) bool {
	z, e := zip.OpenReader(jar)
	if e != nil {
		return false
	}
	defer z.Close()
	index, asset := false, false
	for _, f := range z.File {
		if f.UncompressedSize64 > 0 && f.Mode().IsRegular() {
			if f.Name == "BOOT-INF/classes/static/index.html" {
				index = true
			}
			if strings.HasPrefix(f.Name, "BOOT-INF/classes/static/assets/") {
				asset = true
			}
		}
	}
	return index && asset
}

// The runtime list uses names relative to runtime/, independently of the
// top-level ZIP checksums. Check exact coverage before running any wrapper.
func verifyRuntime(stage string) error {
	dir := filepath.Join(stage, "runtime")
	sums := map[string]string{}
	bad := errors.New("Nginx 或 WinSW 运行时文件清单不完整")
	e := filepath.WalkDir(dir, func(p string, entry os.DirEntry, err error) error {
		if err != nil {
			return bad
		}
		if entry.IsDir() {
			return nil
		}
		rel, e := filepath.Rel(dir, p)
		if e != nil || !entry.Type().IsRegular() {
			return bad
		}
		if rel == "SHA256SUMS" {
			return nil
		}
		f, e := os.Open(p)
		if e != nil {
			return bad
		}
		defer f.Close()
		h := sha256.New()
		if _, e = io.Copy(h, f); e != nil {
			return bad
		}
		sums[filepath.ToSlash(rel)] = hex.EncodeToString(h.Sum(nil))
		return nil
	})
	if e != nil || sums["nginx/conf/mime.types"] == "" || sums["nginx/nginx.exe"] == "" || sums["winsw/WinSW-x64.exe"] == "" || verifyFiles(dir, sums) != nil {
		return bad
	}
	return nil
}
