package main

import (
	"bytes"
	"io"
	"mime"
	"net/http"
	"regexp"
	"strings"

	"golang.org/x/net/html"
)

// Only a production build's local, public entry module is eligible. Do not
// resolve document URLs, follow redirects or execute anything from the page.
var entryModule = regexp.MustCompile(`^/assets/([A-Za-z0-9_-]+/)*[A-Za-z0-9_-]+(\.[A-Za-z0-9_-]+)*\.(m?js)$`)

func pageModule(body []byte) string {
	tok := html.NewTokenizer(bytes.NewReader(body))
	mount, src := false, ""
	for {
		switch tok.Next() {
		case html.ErrorToken:
			if mount && tok.Err() == io.EOF {
				return src
			}
			return ""
		case html.StartTagToken:
			name, more := tok.TagName()
			tag := string(name)
			if tag == "base" {
				return ""
			}
			if tag != "div" && tag != "script" {
				continue
			}
			kind, path := "", ""
			for more {
				var k, v []byte
				k, v, more = tok.TagAttr()
				switch string(k) {
				case "id":
					if tag == "div" && string(v) == "app" {
						mount = true
					}
				case "type":
					kind = string(v)
				case "src":
					path = string(v)
				}
			}
			if tag == "script" && strings.EqualFold(kind, "module") && path != "" && src == "" {
				if len(path) > 240 || !entryModule.MatchString(path) {
					return ""
				}
				src = path
			}
		}
	}
}

func pagePart(port, path string, module bool) []byte {
	if !validPort(port) || (module && !entryModule.MatchString(path)) || (!module && path != "/") {
		return nil
	}
	res, e := localClient.Get("http://127.0.0.1:" + port + path)
	if e != nil {
		return nil
	}
	defer res.Body.Close()
	return webContent(res, module)
}

func webContent(res *http.Response, module bool) []byte {
	if res.StatusCode != http.StatusOK {
		return nil
	}
	typ, _, e := mime.ParseMediaType(res.Header.Get("Content-Type"))
	if e != nil {
		return nil
	}
	if module {
		if typ != "text/javascript" && typ != "application/javascript" {
			return nil
		}
		// A sample detects blank files and the SPA fallback even with a misleading MIME type.
		head, e := io.ReadAll(io.LimitReader(res.Body, 2048))
		head = bytes.TrimSpace(bytes.TrimPrefix(head, []byte{0xef, 0xbb, 0xbf}))
		if e != nil || len(head) == 0 || head[0] == '<' {
			return nil
		}
		return head
	}
	if typ != "text/html" {
		return nil
	}
	body, e := io.ReadAll(io.LimitReader(res.Body, 256*1024+1))
	if e != nil || len(body) > 256*1024 {
		return nil
	}
	return body
}

func (r *Scan) checkWeb(s snapshot) {
	level, detail, fix, page := "skip", "服务未就绪或正在维护，未读取网页资源", "", ""
	if s.running() && s.belongs() && s.config.ready() && s.config.maintenance == "关闭" && s.identity == "一致" && s.health == "UP" && s.entry == "首页及探针可达" {
		src := pageModule(pagePart(s.config.web, "/", false))
		switch {
		case src == "":
			level, detail, fix, page = "warn", "未识别 MRR 首页或启动脚本", "核实网关指向和页面版本，先在服务器浏览器检查能否打开登录页。", "home"
		case len(pagePart(s.config.web, src, true)) == 0:
			level, detail, fix, page = "fail", "首页可达，启动脚本加载异常", "可能出现白屏。核对静态资源路径、响应类型和最近部署记录，暂缓交付。", "logs"
		default:
			level, detail = "ok", "已识别首页，启动脚本类型与开头内容通过检查"
		}
	}
	r.add("WEB-01", "网页启动资源", level, detail, fix, page)
}
