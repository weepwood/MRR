package main

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"unicode"
	"unicode/utf8"
)

const (
	javaKey   = "@jdk"
	jdbcKey   = "spring.datasource.url"
	dbUser    = "spring.datasource.username"
	dbPass    = "spring.datasource.password"
	poolMax   = "spring.datasource.hikari.maximum-pool-size"
	poolMin   = "spring.datasource.hikari.minimum-idle"
	imageUser = "image.username"
	imagePass = "image.password"
)

type field struct {
	key, title, kind, initial string
}

func (f field) masked() bool { return f.kind == "private" }

var formFields = []field{
	{javaKey, "JDK 21 目录", "java", ""},
	{jdbcKey, "PostgreSQL · JDBC 地址", "jdbc", "jdbc:postgresql://127.0.0.1:5432/imgapi?currentSchema=app"},
	{dbUser, "数据库账号", "user", "mrr_app"},
	{dbPass, "数据库密码", "private", ""},
	{imageUser, "影像账号", "private", ""},
	{imagePass, "影像口令", "private", ""},
	{"image.basePath", "影像根目录", "path", "D:/MRR-Images"},
	{"image.url", "影像服务地址", "http", "http://127.0.0.1:8005/ba-img"},
	{"image.server-url-default", "默认影像节点", "http", "http://127.0.0.1:8005/ba-img-00"},
	{"image.server-url-ba01", "影像节点 01", "http", "http://127.0.0.1:8005/ba-img-01"},
	{"image.server-url-ba02", "影像节点 02", "http", "http://127.0.0.1:8005/ba-img-02"},
	{"image.server-url-ba03", "影像节点 03", "http", "http://127.0.0.1:8005/ba-img-03"},
	{poolMax, "连接池上限 · 1 至 200", "max", "20"},
	{poolMin, "最少空闲连接 · 0 至上限", "min", "5"},
	{"logging.level.root", "全局日志 · INFO / WARN / ERROR", "level", "INFO"},
	{"app.status.retention-days", "运行记录保留天数 · 1 至 3650", "days", "365"},
	{"oss.access-key-id", "OSS Access Key ID", "private", ""},
	{"oss.access-key-secret", "OSS Access Key Secret", "private", ""},
	{"logging.level.com.zjcxph.imgapi", "应用日志 · INFO / WARN / ERROR", "level", "INFO"},
	{"logging.level.com.zjcxph.imgapi.mapper", "映射日志 · INFO / WARN / ERROR", "level", "WARN"},
}
var jdbcPattern = regexp.MustCompile(`^jdbc:postgresql://([a-zA-Z0-9_.-]+)(?::([1-9][0-9]{0,4}))?/([A-Za-z0-9_-]+)(\?currentSchema=app)?$`)
var imagePath = regexp.MustCompile(`^[A-Za-z]:/[^<>:"|?*]+$`)
var userPattern = regexp.MustCompile(`^[A-Za-z0-9_.@-]+$`)

func dbAddress(raw string) string {
	m := jdbcPattern.FindStringSubmatch(raw)
	if m == nil {
		return ""
	}
	port := or(m[2], "5432")
	if !validPort(port) {
		return ""
	}
	return net.JoinHostPort(m[1], port)
}

func (f field) check(v string) (string, error) {
	if len(v) > 1000 || !utf8.ValidString(v) || v != strings.TrimSpace(v) || strings.IndexFunc(v, unicode.IsControl) >= 0 || strings.ContainsAny(v, "\u2028\u2029") || strings.Contains(v, "#{") {
		return "", fmt.Errorf("%s 含首尾空白、控制符、表达式或过长", f.title)
	}
	if _, ok := renderValue(v, ""); !ok {
		return "", fmt.Errorf("%s 不能为空或使用占位值", f.title)
	}
	if f.kind == "path" {
		v = strings.ReplaceAll(v, `\`, "/")
	}
	if f.kind != "java" && strings.Contains(v, `\`) {
		return "", fmt.Errorf("%s 不支持反斜杠转义", f.title)
	}
	n, _ := strconv.Atoi(v)
	ok := false
	switch f.kind {
	case "jdbc":
		if dbAddress(v) == "" {
			return "", errors.New("请填写 jdbc:postgresql://主机:端口/库名，可附加 ?currentSchema=app，不可内嵌凭据")
		}
		ok = true
	case "user":
		ok = userPattern.MatchString(v)
	case "private", "java":
		ok = true
	case "http":
		u, e := url.Parse(v)
		ok = e == nil && (u.Scheme == "http" || u.Scheme == "https") && u.Hostname() != "" && u.User == nil && !strings.ContainsAny(v, " ?#") && (u.Port() == "" || validPort(u.Port()))
	case "path":
		ok = imagePath.MatchString(v) && !strings.Contains("/"+v+"/", "/../")
	case "max":
		ok = digits.MatchString(v) && n > 0 && n <= 200
	case "min":
		ok = digits.MatchString(v) && n <= 200
	case "days":
		ok = digits.MatchString(v) && n > 0 && n <= 3650
	case "level":
		v = strings.ToUpper(v)
		ok = v == "INFO" || v == "WARN" || v == "ERROR"
	}
	if !ok {
		if f.kind == "http" {
			return "", fmt.Errorf("请核对%s，地址不可带账号、查询参数或片段", f.title)
		}
		return "", fmt.Errorf("请核对%s的格式或范围", f.title)
	}
	return v, nil
}

type values map[string]string
type edits struct{ prod, secret values }

func validateEdits(input, base values, fresh bool) (edits, error) {
	out := edits{values{}, values{}}
	seen := map[string]bool{}
	for _, f := range formFields {
		v := input[f.key]
		seen[f.key] = true
		if f.key == javaKey && !fresh {
			if v != "" {
				return out, errors.New("禁止在配置中切换 JDK")
			}
			continue
		}
		optional := strings.HasPrefix(f.key, "oss.")
		if v == "" && (!fresh || optional) {
			continue
		}
		val, err := f.check(v)
		if err != nil {
			return out, err
		}
		if f.masked() {
			out.secret[f.key] = val
		} else if f.key != javaKey && val != base[f.key] {
			out.prod[f.key] = val
		}
	}
	for k := range input {
		if !seen[k] {
			return out, errors.New("配置项不允许更改")
		}
	}
	if (out.secret["oss.access-key-id"] == "") != (out.secret["oss.access-key-secret"] == "") {
		return out, errors.New("请成对填写 OSS 凭据")
	}
	if out.prod[poolMax] != "" || out.prod[poolMin] != "" {
		upper, e1 := strconv.Atoi(or(out.prod[poolMax], base[poolMax]))
		lower, e2 := strconv.Atoi(or(out.prod[poolMin], base[poolMin]))
		if e1 != nil || e2 != nil || lower > upper {
			return out, errors.New("请同时核对连接池上限与最少空闲连接，最少空闲数不得超过上限")
		}
	}
	if !fresh && len(out.prod)+len(out.secret) == 0 {
		return out, errors.New("未发现要保存的变更")
	}
	return out, nil
}

// Refuse anything the conservative properties reader cannot round-trip.
func rewrite(text string, changes values) (string, error) {
	p := parseProps(text)
	if p.status != "" {
		return "", errors.New(p.status)
	}
	bom := strings.TrimPrefix(text, "\ufeff")
	prefix := text[:len(text)-len(bom)]
	lines := strings.SplitAfter(bom, "\n")
	found := map[string]bool{}
	for i, line := range lines {
		k, _, has := strings.Cut(line, "=")
		k = strings.TrimSpace(k)
		v, ok := changes[k]
		if !has || !ok {
			continue
		}
		suffix := line[len(strings.TrimRight(line, "\r\n")):]
		lines[i] = line[:strings.IndexByte(line, '=')+1] + v + suffix
		found[k] = true
	}
	result := prefix + strings.Join(lines, "")
	newline := "\n"
	if strings.Contains(text, "\r\n") {
		newline = "\r\n"
	}
	for k, v := range changes {
		if found[k] {
			continue
		}
		if !strings.HasSuffix(result, "\n") {
			result += newline
		}
		result += k + "=" + v + newline
	}
	q := parseProps(result)
	if len(result) > 1<<20 || q.status != "" {
		return "", errors.New("新配置无法安全回读")
	}
	for k, v := range changes {
		if q.values[k] != v {
			return "", errors.New("配置回读不一致")
		}
	}
	return result, nil
}

type configPair struct{ prod, secret string }
type editSession struct {
	root    string
	hashes  [2][32]byte
	visible values
}

func (p configPair) digest() [2][32]byte {
	return [2][32]byte{sha256.Sum256([]byte(p.prod)), sha256.Sum256([]byte(p.secret))}
}
func readPair(root string) (configPair, error) {
	var pair configPair
	if !normalTree(root) {
		return pair, errors.New("安装目录含链接或不可用")
	}
	for rel, dest := range map[string]*string{prodFile: &pair.prod, secretFile: &pair.secret} {
		path := filepath.Join(root, rel)
		fi, err := os.Lstat(path)
		if !plainDir(filepath.Dir(path)) || err != nil || !fi.Mode().IsRegular() || fi.Size() > 1<<20 {
			return pair, errors.New("配置缺失、含链接或文件过大")
		}
		data, err := os.ReadFile(path)
		if err != nil || !utf8.Valid(data) || strings.IndexByte(string(data), 0) >= 0 || parseProps(string(data)).status != "" {
			return pair, errors.New("配置需为无重复键的 UTF-8 单行键值文件")
		}
		*dest = string(data)
	}
	return pair, nil
}
func normalTree(path string) bool {
	if !filepath.IsAbs(path) {
		return false
	}
	for {
		if !plainDir(path) {
			return false
		}
		parent := filepath.Dir(path)
		if parent == path {
			return true
		}
		path = parent
	}
}
func (t task) editAllowed() bool {
	if !t.pc.admin() {
		return false
	}
	for _, id := range []string{backend, gateway} {
		s := t.pc.service(id)
		if !same(s.root, t.root) || (s.state != running && s.state != stopped) {
			return false
		}
	}
	return true
}
func (t task) openEditor() (editSession, error) {
	var s editSession
	if !t.editAllowed() {
		return s, errors.New("编辑需管理员权限和两项服务的可信注册目录")
	}
	raw, e := readPair(t.root)
	if e != nil {
		return s, e
	}
	s = editSession{t.root, raw.digest(), values{}}
	p, sec := parseProps(raw.prod), parseProps(raw.secret)
	for _, f := range formFields {
		if f.key == javaKey {
			continue
		}
		_, prod := p.values[f.key]
		_, private := sec.values[f.key]
		if (f.masked() && prod) || (!f.masked() && private) {
			return editSession{}, errors.New("配置来源冲突，请核对普通与受限配置")
		}
		if f.masked() || !prod {
			continue
		}
		val := p.values[f.key]
		if clean, err := f.check(val); err == nil && clean == val {
			s.visible[f.key] = val
		}
	}
	return s, nil
}
func (t task) save(s editSession, input values) error {
	if !same(s.root, t.root) || !t.editAllowed() {
		return errors.New("实例或权限已变化")
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return e
	}
	defer unlock()
	raw, e := readPair(t.root)
	if e != nil || raw.digest() != s.hashes {
		return errors.New("配置已更改或不可用，请重新打开编辑页")
	}
	delta, e := validateEdits(input, parseProps(raw.prod).values, false)
	if e != nil {
		return e
	}
	changed := map[string]string{}
	for path, part := range map[string]struct {
		before  string
		changes values
	}{prodFile: {raw.prod, delta.prod}, secretFile: {raw.secret, delta.secret}} {
		if len(part.changes) == 0 {
			continue
		}
		body, err := rewrite(part.before, part.changes)
		if err != nil {
			return err
		}
		changed[path] = body
	}
	if !t.editAllowed() {
		return errors.New("服务状态已变化")
	}
	if e = commitChanges(t.root, raw, changed, os.Rename); e != nil {
		return e
	}
	t.log("已备份并复核配置。需按维护流程重启后端使变更生效")
	return nil
}
