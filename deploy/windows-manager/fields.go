package main

import (
	"errors"
	"fmt"
	"net"
	"net/url"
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
	{"logging.level.com.weepwood.imgapi", "应用日志 · INFO / WARN / ERROR", "level", "INFO"},
	{"logging.level.com.weepwood.imgapi.mapper", "映射日志 · INFO / WARN / ERROR", "level", "WARN"},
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
	if fresh {
		if input[managedDB] != "" {
			if err := freshInputs(input); err != nil {
				return out, err
			}
			seen[managedDB] = true
			seen[newPort] = true
			seen[dataVolume] = true
		}
		if _, err := installPorts(input); err != nil {
			return out, err
		}
		for _, k := range portKeys {
			seen[k] = true
		}
	}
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
