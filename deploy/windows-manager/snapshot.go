package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"
)

const backend = "MRR-Backend"
const gateway = "MRR-Gateway"
const running = "运行中"
const stopped = "已停止"
const version = "0.2.0"

// Populated by the release job. This is the origin of the tool, not the
// running application's identity (which comes from the service probes).
var bundleRelease string

func managerTitle() string {
	title := "MRR 部署管理中心   ·   " + version
	if v, id, ok := strings.Cut(bundleRelease, "@"); ok && semver.MatchString(v) && len(id) == 40 && revision.MatchString(id) {
		title += "   /   随包 v" + v + "  " + id[:8]
	}
	return title
}

type service struct {
	state, root string
	pid         uint32
}
type snapshot struct {
	root                    string
	back, gate              service
	config                  configuration
	current                 manifest
	health, identity, entry string
	linkError               string
	disk                    uint64
	updated                 time.Time
}
type machine interface {
	service(string) service
	control(string, string, service, bool) error
	disk(string) uint64
	admin() bool
	idle(string) bool
	lock() (func(), error)
	reload(string, bool) error
}

func same(a, b string) bool {
	return a != "" && b != "" && strings.EqualFold(filepath.Clean(a), filepath.Clean(b))
}
func plainDir(p string) bool {
	f, e := os.Lstat(p)
	return e == nil && f.IsDir() && f.Mode()&(os.ModeSymlink|os.ModeIrregular) == 0
}
func currentPath(root, link string) (string, error) {
	p := filepath.Join(root, link)
	st, e := os.Lstat(p)
	if errors.Is(e, os.ErrNotExist) {
		return "", nil
	}
	if e != nil {
		return "", errors.New("无法读取 " + link + " 目录")
	}
	// Modern Go may classify a Windows directory junction as ModeIrregular.
	// Readlink must still identify a real junction or symlink to a managed directory.
	if st.Mode()&(os.ModeSymlink|os.ModeIrregular) == 0 {
		if link == "current" && st.IsDir() {
			ls, err := os.ReadDir(p)
			if err == nil && len(ls) == 0 {
				return "", nil
			}
		}
		return "", errors.New(link + " 不是受管理链接，不覆盖普通目录")
	}
	target, e := os.Readlink(p)
	if e != nil {
		return "", errors.New("无法取得版本链接")
	}
	if !filepath.IsAbs(target) {
		target = filepath.Join(root, target)
	}
	target = filepath.Clean(target)
	if !same(filepath.Dir(target), filepath.Join(root, "releases")) || !plainDir(target) {
		return "", errors.New("版本链接失效或指向发布目录之外")
	}
	return target, nil
}
func installed(root string) (manifest, error) {
	p, e := currentPath(root, "current")
	if e != nil || p == "" {
		return manifest{}, e
	}
	m, e := readManifest(p)
	if e != nil {
		return manifest{}, e
	}
	if !strings.EqualFold(filepath.Base(p), m.dir()) {
		return manifest{}, errors.New("版本目录名与发布清单不符")
	}
	return m, nil
}
func changeLink(root, key, target string) error {
	old, e := currentPath(root, key)
	if e != nil {
		return e
	}
	if same(old, target) {
		return nil
	}
	if !same(filepath.Dir(target), filepath.Join(root, "releases")) || !plainDir(target) {
		return errors.New("新版本目录无效")
	}
	temp, e := os.MkdirTemp(root, ".mrr-switch-")
	if e != nil {
		return errors.New("无法准备链接切换")
	}
	defer os.Remove(temp)
	orig, next, backup := filepath.Join(root, key), filepath.Join(temp, "next"), filepath.Join(temp, "old")
	if releaseLink(target, next) != nil {
		return errors.New("无法创建目录联接，需使用本地 NTFS 和受信任的安装目录")
	}
	defer os.Remove(next)
	_, err := os.Lstat(orig)
	exists := err == nil
	if exists && os.Rename(orig, backup) != nil {
		return errors.New("无法移动旧链接，请保持维护并检查占用")
	}
	if os.Rename(next, orig) != nil {
		if exists && os.Rename(backup, orig) != nil {
			return errors.New("切换中断，旧链接保留在安装目录 .mrr-switch-* 中，禁止重试")
		}
		return errors.New("链接切换失败，未启用新版本")
	}
	if exists {
		_ = os.Remove(backup)
	}
	if got, err := currentPath(root, key); err != nil || !same(got, target) {
		return errors.New("链接切换后无法确认目标")
	}
	return nil
}

var localClient = &http.Client{
	Transport: &http.Transport{Proxy: nil, DisableKeepAlives: true, MaxResponseHeaderBytes: 32768},
	Timeout:   2200 * time.Millisecond, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse },
}

func probe(port, path string) (int, []byte) {
	if !validPort(port) {
		return 0, nil
	}
	r, e := localClient.Get("http://127.0.0.1:" + port + path)
	if e != nil {
		return 0, nil
	}
	defer r.Body.Close()
	if path == "/" {
		return r.StatusCode, nil
	}
	b, e := io.ReadAll(io.LimitReader(r.Body, 131073))
	if e != nil || len(b) > 131072 {
		return 0, nil
	}
	return r.StatusCode, b
}
func health(port string) string {
	code, b := probe(port, "/actuator/health")
	var result struct{ Status string }
	if code != 0 && json.Unmarshal(b, &result) == nil {
		if result.Status == "UP" && code == 200 {
			return "UP"
		}
		if result.Status == "DOWN" || result.Status == "OUT_OF_SERVICE" {
			return "未就绪"
		}
	}
	return "未核实"
}
func identity(port string, m manifest) string {
	code, b := probe(port, "/actuator/info")
	var data struct {
		Build struct{ Version string }
		Git   struct{ Commit struct{ ID string } }
	}
	if code != 200 || json.Unmarshal(b, &data) != nil || data.Build.Version == "" || data.Git.Commit.ID == "" || m.Version == "" {
		return "未核实"
	}
	if m.matches(data.Build.Version, data.Git.Commit.ID) {
		return "一致"
	}
	return "不一致"
}
func entry(port string) string {
	code, _ := probe(port, "/")
	switch code {
	case 503:
		return "维护响应 503"
	case 200:
		status, b := probe(port, "/healthz.txt")
		if status == 200 && strings.TrimSpace(string(b)) == "ok" {
			return "首页及探针可达"
		}
		return "探针未通过"
	}
	if code > 0 {
		return fmt.Sprintf("HTTP %d", code)
	}
	return "未核实"
}
func idlePort(port string) bool {
	if !validPort(port) {
		return false
	}
	l, e := net.Listen("tcp4", "127.0.0.1:"+port)
	if e != nil {
		return false
	}
	l.Close()
	return true
}
func inspect(pc machine, root string) snapshot {
	s := snapshot{root: root, back: pc.service(backend), gate: pc.service(gateway), config: readConfig(root), disk: pc.disk(root), health: "未运行", identity: "未核实", entry: "未运行"}
	m, err := installed(root)
	s.current = m
	if err != nil {
		s.linkError = err.Error()
	}
	var wg sync.WaitGroup
	if s.back.state == running && same(s.back.root, root) {
		wg.Add(2)
		go func() { defer wg.Done(); s.health = health(s.config.management) }()
		go func() { defer wg.Done(); s.identity = identity(s.config.management, m) }()
	} else if s.back.state != stopped {
		s.health = "未核实"
	}
	if s.gate.state == running && same(s.gate.root, root) {
		wg.Add(1)
		go func() { defer wg.Done(); s.entry = entry(s.config.web) }()
	} else if s.gate.state != stopped {
		s.entry = "未核实"
	}
	wg.Wait()
	s.updated = time.Now()
	return s
}
func (s snapshot) running() bool { return s.back.state == running && s.gate.state == running }
func (s snapshot) stopped() bool { return s.back.state == stopped && s.gate.state == stopped }
func (s snapshot) belongs() bool { return same(s.root, s.back.root) && same(s.root, s.gate.root) }
func (s snapshot) summary() string {
	switch {
	case s.back.state == "未安装" && s.gate.state == "未安装":
		return "未注册 MRR 服务  ·  在「版本部署」选择全新安装"
	case !s.belongs():
		return "服务归属或查询权限待核实"
	case s.linkError != "":
		return s.linkError
	case !s.config.ready():
		return "配置待核对  ·  " + s.config.issues[0]
	case s.current.Version == "" && s.stopped():
		return "已初始化，等待首次部署"
	case s.stopped():
		return "服务已停止"
	case !s.running():
		return "服务状态不一致或正在切换"
	case s.health != "UP" || s.identity != "一致":
		return "后端健康或运行身份待核实"
	case s.config.maintenance == "开启" && s.entry == "维护响应 503":
		return "维护中  ·  暂停访问"
	case s.config.maintenance != "关闭" || s.entry != "首页及探针可达":
		return "网关入口待核实"
	default:
		return "运行正常  ·  构建与发布清单一致"
	}
}
func (s snapshot) overview() string {
	if s.back.state == "未安装" && s.gate.state == "未安装" {
		return "开始部署 MRR\r\n\r\n1. 请使用管理员身份，在上方载入尚不存在的本机安装目录。\r\n2. 准备 JDK 21、PostgreSQL 16 专用空库和影像账号。\r\n3. 打开「版本部署」，选择完整 ZIP 并核对摘要，点击「全新安装」。\r\n\r\n已有数据或迁移自旧服务器时请按恢复规程操作，切勿使用首装生成新的主密钥。"
	}
	c := s.config
	disk := "未核实"
	if s.disk > 0 {
		disk = fmt.Sprintf("%.1f GiB", float64(s.disk)/(1<<30))
	}
	config := "关键文件项通过"
	if !c.ready() {
		config = fmt.Sprintf("%d 项待检查", len(c.issues))
	}
	v := "尚未部署"
	if s.current.Version != "" {
		v = s.current.dir()
	} else if s.linkError != "" {
		v = s.linkError
	}
	lines := []string{
		"服务与入口",
		"  后端      " + s.back.state + "     ·     业务端口 " + or(c.app, "未知") + "     ·     健康 " + s.health,
		"  网关      " + s.gate.state + "     ·     入口端口 " + or(c.web, "未知") + "     ·     " + s.entry,
		"  维护      " + c.maintenance + "     ·     前端 " + c.frontend,
		"",
		"版本与环境",
		"  当前发布     " + v,
		"  运行身份     " + s.identity + "     ·     管理端口 " + or(c.management, "未知"),
		"  配置检查     " + config + "     ·     磁盘可用 " + disk,
		"  数据库        外部依赖，未直连检查，启停操作不会关闭 PostgreSQL。",
	}
	if len(c.issues) > 0 {
		lines = append(lines, "", strings.Join(c.issues, "  /  "))
	}
	return strings.Join(lines, "\r\n")
}
