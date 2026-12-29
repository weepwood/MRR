package main

import (
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"unicode/utf8"
)

const prodFile = "config/application-prod.properties"
const secretFile = "secrets/application-secrets.properties"
const maintenanceFile = "config/nginx/maintenance.inc"
const nginxFile = "config/nginx/nginx.conf"
const configSchema = 2

func smallFile(path string) (string, error) {
	f, e := os.Open(path)
	if e != nil {
		return "", e
	}
	defer f.Close()
	b, e := io.ReadAll(io.LimitReader(f, (1<<20)+1))
	if e != nil || len(b) > 1<<20 || !utf8.Valid(b) || strings.IndexByte(string(b), 0) >= 0 {
		return "", errors.New("文件超限或编码异常")
	}
	return strings.TrimPrefix(string(b), "\ufeff"), nil
}
func reason(e error) string {
	switch {
	case e == nil:
		return ""
	case errors.Is(e, os.ErrNotExist):
		return "缺失"
	case errors.Is(e, os.ErrPermission):
		return "无权读取"
	default:
		return "无法核实"
	}
}

type properties struct {
	values map[string]string
	status string
}

var propKey = regexp.MustCompile(`^[a-zA-Z0-9_.\[\]-]+$`)

func readProps(path string) properties {
	text, err := smallFile(path)
	if err != nil {
		return properties{map[string]string{}, reason(err)}
	}
	return parseProps(text)
}
func parseProps(text string) properties {
	p := properties{map[string]string{}, ""}
	text = strings.TrimPrefix(text, "\ufeff")
	for _, line := range strings.Split(text, "\n") {
		line = strings.TrimSpace(line)
		if line == "" || strings.HasPrefix(line, "#") || strings.HasPrefix(line, "!") {
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		k = strings.TrimSpace(k)
		if !ok || !propKey.MatchString(k) || strings.HasSuffix(line, `\`) {
			p.status = "含复杂语法，需人工核对"
			continue
		}
		if _, duplicate := p.values[k]; duplicate {
			p.status = "存在重复键"
		}
		p.values[k] = strings.TrimSpace(v)
	}
	return p
}

type setting struct {
	group, title, key, kind string
	private, required       bool
}

var settings = []setting{
	{"服务", "敏感配置导入", "spring.config.import", "", false, false},
	{"服务", "公开管理端点", "management.endpoints.web.exposure.include", "endpoints", false, false},
	{"服务", "健康详情策略", "management.endpoint.health.show-details", "enum", false, false},
	{"服务", "运行信息", "management.info.env.enabled", "bool", false, false},
	{"服务", "API 文档", "springdoc.api-docs.enabled", "bool", false, false},
	{"服务", "Swagger 界面", "springdoc.swagger-ui.enabled", "bool", false, false},
	{"服务", "业务端口", "server.port", "port", false, true},
	{"服务", "管理端口", "management.server.port", "port", false, true},
	{"服务", "业务绑定", "server.address", "bind", false, true},
	{"服务", "管理绑定", "management.server.address", "bind", false, true},
	{"服务", "优雅停机", "spring.lifecycle.timeout-per-shutdown-phase", "duration", false, false},
	{"数据库", "连接地址", "spring.datasource.url", "db", false, true},
	{"数据库", "连接账号", "spring.datasource.username", "", false, true},
	{"数据库", "连接密码", "spring.datasource.password", "", true, true},
	{"数据库", "连接池上限", "spring.datasource.hikari.maximum-pool-size", "number", false, false},
	{"数据库", "最少空闲连接", "spring.datasource.hikari.minimum-idle", "number", false, false},
	{"影像", "根目录", "image.basePath", "", false, false},
	{"影像", "服务地址", "image.url", "", false, false},
	{"影像", "默认节点", "image.server-url-default", "", false, false},
	{"影像", "节点 01", "image.server-url-ba01", "", false, false},
	{"影像", "节点 02", "image.server-url-ba02", "", false, false},
	{"影像", "节点 03", "image.server-url-ba03", "", false, false},
	{"影像", "服务账号", "image.username", "", true, false},
	{"影像", "服务口令", "image.password", "", true, false},
	{"存储", "OSS 标识", "oss.access-key-id", "", true, false},
	{"存储", "OSS 口令", "oss.access-key-secret", "", true, false},
	{"存储", "凭据保护", "mrr.oss.vault.enabled", "bool", true, false},
	{"存储", "OSS 主密钥", "mrr.oss.vault.key", "", true, false},
	{"安全", "JWT 签名密钥", "JWT_SECRET_KEY", "", true, true},
	{"安全", "AES 密钥", "aes.secret.key", "", true, true},
	{"安全", "开发者模式", "mrr.developer-mode.allowed", "bool", false, false},
	{"安全", "可信代理地址", "mrr.developer-mode.trusted-proxy-addresses", "", false, false},
	{"安全", "初始管理员凭据文件", "mrr.bootstrap.admin-secret-file", "", true, false},
	{"存储", "导出暂存目录", "archive.export.temp-directory", "", false, false},
	{"外部调阅", "会话有效秒数", "mrr.integration.session-ttl-seconds", "number", true, false},
	{"外部调阅", "时钟容差（秒）", "mrr.integration.timestamp-tolerance-seconds", "number", true, false},
	{"外部调阅", "单票最大档案数", "mrr.integration.max-archives-per-ticket", "number", true, false},
	{"外部调阅", "客户端开关", "mrr.integration.clients[0].enabled", "bool", true, false},
	{"外部调阅", "接入开关", "mrr.integration.enabled", "bool", true, false},
	{"外部调阅", "客户端标识", "mrr.integration.clients[0].client-id", "", true, false},
	{"外部调阅", "客户端密钥", "mrr.integration.clients[0].secret", "", true, false},
	{"外部调阅", "客户端白名单", "mrr.integration.clients[0].allowed-ips[0]", "", true, false},
	{"外部调阅", "票据有效秒数", "mrr.integration.ticket-ttl-seconds", "number", true, false},
	{"日志", "文件位置", "logging.file.name", "", false, false},
	{"日志", "全局级别", "logging.level.root", "enum", false, false},
	{"日志", "应用级别", "logging.level.com.zjcxph.imgapi", "enum", false, false},
	{"日志", "映射层级别", "logging.level.com.zjcxph.imgapi.mapper", "enum", false, false},
	{"运行", "前端健康地址", "app.status.frontend-health-url", "", false, false},
	{"运行", "状态时区", "app.status.zone-id", "enum", false, false},
	{"运行", "状态检查", "app.status.enabled", "bool", false, false},
	{"运行", "状态保留天数", "app.status.retention-days", "number", false, false},
	{"运行", "OCR 并发", "ocr.runtime.max-workers", "number", false, false},
	{"运行", "OCR 自动应用", "ocr.runtime.auto-apply-allowed", "bool", false, false},
	{"运行", "网页重启", "mrr.backend.restart.enabled", "bool", false, false},
}
var digits = regexp.MustCompile(`^[0-9]{1,8}$`)
var duration = regexp.MustCompile(`^[0-9]{1,6}(ms|s|m|h)$`)
var dbURL = regexp.MustCompile(`^jdbc:postgresql://(127\.0\.0\.1|localhost)(:[0-9]{1,5})?/`)
var listener = regexp.MustCompile(`(?m)^\s*listen[ \t]+(?:127\.0\.0\.1:|0\.0\.0\.0:)?([0-9]+)(?:[ \t]+default_server)?[ \t]*;`)

func validPort(s string) bool {
	n, err := strconv.Atoi(s)
	return err == nil && n > 0 && n <= 65535 && strconv.Itoa(n) == s
}
func renderValue(v, kind string) (string, bool) {
	if v == "" {
		return "未配置", false
	}
	upper := strings.ToUpper(v)
	for _, marker := range []string{"CHANGE_ME", "CHANGEME", "CHANGE-ME", "REPLACE_WITH", "REPLACE-WITH", "REPLACE_ME", "REPLACE-ME", "YOUR_SECRET", "YOUR-SECRET", "YOUR-OWN", "YOUR_OWN", "{{", "CHOOSE_VERSION"} {
		if strings.Contains(upper, marker) {
			return "占位，待填写", false
		}
	}
	if strings.Contains(v, "${") {
		return "含变量，未核实", false
	}
	switch kind {
	case "enum":
		switch v {
		case "INFO", "DEBUG", "WARN", "TRACE", "ERROR", "OFF", "never", "always", "when-authorized", "Asia/Shanghai", "UTC":
			return v, true
		}
		return "自定义值（已隐藏）", true
	case "endpoints":
		for _, field := range strings.Split(v, ",") {
			switch field {
			case "health", "info", "prometheus", "metrics":
			default:
				return "自定义值（已隐藏）", true
			}
		}
		return v, true
	case "port":
		if validPort(v) {
			return v, true
		}
	case "number":
		if digits.MatchString(v) {
			return v, true
		}
	case "duration":
		if duration.MatchString(v) {
			return v, true
		}
	case "bind":
		if v == "127.0.0.1" {
			return v, true
		}
	case "db":
		if dbURL.MatchString(v) {
			return "本机 PostgreSQL（连接串已隐藏）", true
		}
		if strings.HasPrefix(v, "jdbc:postgresql:") {
			return "PostgreSQL（连接串已隐藏）", true
		}
	case "bool":
		if v == "false" {
			return "关闭", true
		}
		if v == "true" {
			return "开启", true
		}
	default:
		return "已配置（值已隐藏）", true
	}
	return "格式或取值待核实", false
}

type configuration struct {
	app, management, web, maintenance, frontend string
	rows, issues                                []string
	unknown                                     int
}

func (c configuration) ready() bool { return len(c.issues) == 0 }
func (c configuration) text(q string) string {
	q = strings.ToLower(strings.TrimSpace(q))
	var out []string
	for _, r := range c.rows {
		if strings.Contains(strings.ToLower(r), q) {
			out = append(out, r)
		}
	}
	if len(out) == 0 {
		return "未找到匹配项。请按中文名或完整配置键搜索。"
	}
	return strings.Join(out, "\r\n")
}
func readConfig(root string) configuration {
	var c configuration
	file := func(p string) string { return filepath.Join(root, p) }
	p, s := readProps(file(prodFile)), readProps(file(secretFile))
	for _, f := range []struct{ name, status string }{{"普通配置", p.status}, {"受限配置", s.status}} {
		if f.status != "" {
			c.issues = append(c.issues, f.name+" · "+f.status)
		}
	}
	c.app = p.values["server.port"]
	c.management = p.values["management.server.port"]
	if !validPort(c.app) {
		c.app = ""
	}
	if !validPort(c.management) {
		c.management = ""
	}
	n, _ := smallFile(file(nginxFile))
	matches := listener.FindAllStringSubmatch(n, -1)
	if len(matches) == 1 && validPort(matches[0][1]) {
		c.web = matches[0][1]
	} else {
		c.issues = append(c.issues, "需单一可识别的网关监听端口")
	}
	if !strings.Contains(n, "maintenance.inc") {
		c.issues = append(c.issues, "网关未识别维护配置")
	}
	if !strings.Contains(p.values["spring.config.import"], "secrets/application-secrets.properties") {
		c.issues = append(c.issues, "受限配置导入路径需核对")
	}
	m, me := smallFile(file(maintenanceFile))
	c.maintenance = "未知"
	if me == nil {
		switch strings.TrimSpace(m) {
		case "return 503;":
			c.maintenance = "开启"
		case "# maintenance disabled":
			c.maintenance = "关闭"
		}
	}
	if c.maintenance == "未知" {
		c.issues = append(c.issues, "维护文件非标准或缺失")
	}
	mode, _ := smallFile(file("config/nginx/frontend-mode.inc"))
	c.frontend = "未知或自定义"
	if strings.Contains(mode, "proxy_pass http://mrr_backend") {
		c.frontend = "JAR 内嵌"
	} else if strings.Contains(mode, "current/frontend") {
		c.frontend = "外置前端"
	}
	c.rows = append(c.rows, "网关  ·  监听端口    "+or(c.web, "未核实")+"    [nginx.conf]", "网关  ·  维护文件    "+c.maintenance+"    [maintenance.inc]", "网关  ·  前端模式    "+c.frontend+"    [frontend-mode.inc]")
	known := map[string]bool{}
	for _, item := range settings {
		known[item.key] = true
		source, label := p, "普通"
		if item.private {
			source, label = s, "受限"
		}
		if item.key == "mrr.oss.vault.key" && s.values["mrr.oss.vault.enabled"] == "true" {
			item.required = true
		}
		if strings.HasPrefix(item.key, "mrr.integration.clients[0]") && s.values["mrr.integration.enabled"] == "true" {
			item.required = true
		}
		value, ok := renderValue(source.values[item.key], item.kind)
		if source.status != "" {
			value = source.status
			ok = false
		}
		_, inProd := p.values[item.key]
		_, inSecret := s.values[item.key]
		if inProd && inSecret {
			value = "多来源，需核对"
			ok = false
		}
		if !ok && item.required {
			c.issues = append(c.issues, item.title+" · "+value)
		}
		if !item.required && value == "未配置" {
			value = "未显式设置"
		}
		c.rows = append(c.rows, fmt.Sprintf("%s  ·  %s     %s     [%s]   %s", item.group, item.title, value, label, item.key))
	}
	for _, props := range []properties{p, s} {
		for k := range props.values {
			if !known[k] {
				c.unknown++
			}
		}
	}
	if c.web == c.app || c.management == c.app || c.management == c.web {
		c.issues = append(c.issues, "端口冲突")
	}
	return c
}
func or(s, alt string) string {
	if s == "" {
		return alt
	}
	return s
}
