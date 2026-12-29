package main

import (
	"io"
	"net/http"
	"strings"
	"testing"
	"time"
)

type moduleResponder func(*http.Request) *http.Response

func (h moduleResponder) RoundTrip(r *http.Request) (*http.Response, error) { return h(r), nil }

func TestWebReadiness(t *testing.T) {
	const js = "/assets/index-B1_x.js"
	const page = `<!doctype html><script crossorigin type="module" src="/assets/index-B1_x.js"></script><div id="app"></div>`
	orig := localClient
	defer func() { localClient = orig }()
	for _, c := range []struct {
		title, body, typ, content, level string
		count                            int
	}{
		{"healthy", page, "application/javascript; charset=utf-8", "import './vendor.js'", "ok", 2},
		{"fallback", page, "text/html", page, "fail", 2},
		{"fake js", page, "text/javascript", "   <!doctype html>", "fail", 2},
		{"empty", page, "text/javascript", "", "fail", 2},
		{"login", "<html>unexpected</html>", "text/javascript", "x", "warn", 1},
		{"URL", strings.Replace(page, js, "https://external.invalid/assets/main.js", 1), "text/javascript", "x", "warn", 1},
		{"traversal", strings.Replace(page, js, "/assets/../main.js", 1), "text/javascript", "x", "warn", 1},
		{"query", strings.Replace(page, js, js+"?key=raw-session", 1), "text/javascript", "x", "warn", 1},
		{"missing mount", strings.Replace(page, "id=", "data-id=", 1), "text/javascript", "x", "warn", 1},
		{"oversize", page + strings.Repeat("x", 256<<10), "text/javascript", "x", "warn", 1},
		{"maintenance", page, "text/javascript", "x", "skip", 0},
	} {
		t.Run(c.title, func(t *testing.T) {
			calls := 0
			localClient = &http.Client{Transport: moduleResponder(func(r *http.Request) *http.Response {
				calls++
				if r.URL.Host != "127.0.0.1:8585" || r.Method != "GET" || r.URL.RawQuery != "" {
					t.Fatal("unexpected request")
				}
				typ, body := "text/html", c.body
				if calls == 2 {
					typ, body = c.typ, c.content
				}
				if calls == 1 && r.URL.Path != "/" || calls == 2 && r.URL.Path != js {
					t.Fatal("wrong resource")
				}
				return &http.Response{StatusCode: 200, Header: http.Header{"Content-Type": {typ}}, Body: io.NopCloser(strings.NewReader(body))}
			})}
			svc := service{state: running, root: "demo"}
			s := snapshot{root: "demo", back: svc, gate: svc, identity: "一致", health: "UP", entry: "首页及探针可达"}
			s.config.web = "8585"
			s.config.maintenance = "关闭"
			if c.title == "maintenance" {
				s.config.maintenance = "开启"
			}
			var r Scan
			r.checkWeb(s)
			checkLevel(t, r, "WEB-01", c.level)
			if calls != c.count || strings.Contains(r.render(), "assets") || strings.Contains(r.render(), "raw-session") {
				t.Fatal("request scope or report invalid")
			}
		})
	}
}

func TestStaleManualSamples(t *testing.T) {
	now := time.Date(2026, 12, 29, 8, 0, 0, 0, time.Local)
	d := watchState{}
	d.Rules.Minutes = 5
	d.Last = now.Add(-10 * time.Minute).Format(time.DateTime)
	if d.view("test", now).SampleOld {
		t.Fatal("too soon")
	}
	if r := d.view("test", now.Add(time.Second)); !r.SampleOld || r.Stale {
		t.Fatal("manual result should expire independently of scheduler state")
	}
	if !d.view("test", now.Add(-time.Hour)).SampleOld {
		t.Fatal("future timestamp cannot imply health")
	}
}
