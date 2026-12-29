package main

import (
	"errors"
	"io"
	"net/http"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestClientScope(t *testing.T) {
	proof := clientTarget{"http://10.1.2.3", "10.1.2.3"}
	if !proof.approved(proof.address+"/", time.Minute) || proof.approved("https://10.1.2.3", 0) || proof.approved(proof.address, 6*time.Minute) || proof.approved(proof.address, -1) || (clientTarget{}).approved(proof.address, 0) {
		t.Fatal("approval not tied to exact recent check")
	}
	for _, s := range []string{"https://10.1.2.3", "http://172.18.5.10:8090/", "https://mrr.hospital.test/", "http://192.168.60.1/"} {
		if _, e := clientURL(s); e != nil {
			t.Fatal(s)
		}
	}
	for _, s := range []string{"http://127.0.0.1", "http://10.1.1.1/a", "http://10.1.1.1:0", "http://10.1.1.1:100000", "https://user@10.1.1.1", "http://169.254.3.1", "https://8.8.8.8", "http://localhost", "http://[::1]", "http://10.0.1.1/?id=x", "file:///x", "https://site.example/#abc", "http://10.0.0.1/%2f", "http://mrr.local\\x", "http://host.test:", "http://10.0.0.1/a/../"} {
		if _, e := clientURL(s); e == nil {
			t.Fatal("accepted", s)
		}
	}
	const html = `<div id="app"></div><script type="module" src="/assets/main-1.js"></script>`
	for _, v := range []struct {
		path  string
		code  int
		body  string
		ok    bool
		calls int
	}{
		{"", 200, "", true, 3}, {"/", 302, "", false, 1}, {"/", 503, "", false, 1}, {"/", 200, strings.Replace(html, "/assets/main-1.js", "https://other.test/a.js", 1), false, 2},
		{"/healthz.txt", 200, "not ok", false, 3}, {"/assets/main-1.js", 200, "<!doctype html>", false, 3}, {"/assets/main-1.js", 404, "export default 1", false, 3},
	} {
		var n int
		r := probeClient("https://site.hospital.test", moduleResponder(func(r *http.Request) *http.Response {
			n++
			if r.Method != "GET" || r.Host != "site.hospital.test" || r.URL.RawQuery != "" || len(r.Header) != 0 {
				t.Fatal("request escaped scope")
			}
			path := r.URL.Path
			mime := map[string]string{"/": "text/html", "/assets/main-1.js": "text/javascript", "/healthz.txt": "text/plain"}[path]
			if mime == "" {
				t.Fatal("unexpected path")
			}
			code, body := 200, map[string]string{"/": html, "/assets/main-1.js": "export default 1", "/healthz.txt": "ok"}[path]
			if path == v.path {
				code, body = v.code, v.body
			}
			return &http.Response{StatusCode: code, Header: http.Header{"Content-Type": {mime}, "Location": {"https://other.test"}}, Body: io.NopCloser(strings.NewReader(body))}
		}))
		if r.OK != v.ok || n != v.calls || len(r.Steps) != 4 {
			t.Fatal(v, r, n)
		}
	}
}
func TestPeerReminders(t *testing.T) {
	now := time.Now().Truncate(time.Second)
	p := planState{Mode: peerMode, PlanView: PlanView{Enabled: true, Started: now.Format(time.DateTime)}}
	if p.accept("1", now) == nil || p.acknowledge("1", now) == nil {
		t.Fatal("no incident")
	}
	hit := func(ok bool) { p.observeClient(ClientCheck{OK: ok}, now) }
	hit(false)
	hit(false)
	hit(true)
	hit(false)
	hit(false)
	if p.shouldNotify(now) {
		t.Fatal("transient failure")
	}
	hit(false)
	if !p.shouldNotify(now) || !p.Alarm {
		t.Fatal("missing alarm")
	}
	p.Reminder = now.Format(time.DateTime)
	if p.shouldNotify(now) || !p.shouldNotify(now.Add(16*time.Minute)) {
		t.Fatal("retry interval")
	}
	if p.acknowledge("1", now) != nil || p.shouldNotify(now.Add(time.Hour)) {
		t.Fatal("ack failed")
	}
	hit(true)
	if p.accept("1", now) == nil {
		t.Fatal("insufficient evidence")
	}
	hit(true)
	if p.accept("1", now.Add(11*time.Minute)) == nil || p.view(now.Add(time.Hour), true).Warning == "" {
		t.Fatal("expired success")
	}
	if p.accept("1", now) != nil || p.Alarm {
		t.Fatal("not resolved")
	}
	hit(false)
	hit(false)
	hit(false)
	if !p.shouldNotify(now) {
		t.Fatal("new incident must notify")
	}
}
func TestDailyWindowAndPersistence(t *testing.T) {
	now := time.Date(2026, 12, 28, 2, 0, 0, 0, time.Local)
	p := planState{Mode: dailyMode, Root: "fixture", Grant: strings.Repeat("a", 64), PlanView: PlanView{Enabled: true, Started: now.Add(-time.Hour).Format(time.DateTime), Clock: "02:00"}}
	dir := filepath.Join(t.TempDir(), "state")
	if newPrivateDir(dir) != nil {
		t.Fatal("private directory")
	}
	save := func() error { return p.save(dir) }
	n := 0
	run := func() error { n++; return nil }
	if p.daily(now.Add(-time.Second), save, run) != nil || n != 0 {
		t.Fatal("early")
	}
	if p.daily(now, save, run) != nil || n != 1 || p.Status != "ok" {
		t.Fatal("missed backup")
	}
	fresh, e := readPlan(dir, dailyMode)
	if e != nil || fresh.Day != p.Day || fresh.daily(now.Add(time.Minute), save, run) != nil || n != 1 {
		t.Fatal("duplicate after restart", e)
	}
	if p.daily(now.Add(27*time.Hour), save, run) == nil || n != 1 || !p.Alarm {
		t.Fatal("too late")
	}
	if p.daily(now.Add(48*time.Hour), func() error { return errors.New("full") }, run) == nil || n != 1 {
		t.Fatal("started without durable claim")
	}
	if nextDaily(now, "02:00").Day() != 29 || planClock("2:00") || planClock("24:00") {
		t.Fatal("clock")
	}
	if p.view(now, false).Warning == "" {
		t.Fatal("missing task")
	}
	for i := 0; i < 17; i++ {
		p.record(now, "SYSTEM", "test")
	}
	if save() != nil || len(p.History) != 16 {
		t.Fatal("recent events")
	}
	older, _ := filepath.Glob(filepath.Join(dir, "history-*.json"))
	if len(older) != 1 {
		t.Fatal("lost history")
	}
	if _, e = readPlan(dir, peerMode); e == nil {
		t.Fatal("wrong plan")
	}
}
func TestPlannedTaskOwnership(t *testing.T) {
	file := `C:\Program Files\MRR-Manager-ClientWatch\MRR-Manager.exe`
	for _, mode := range []string{peerMode, dailyMode} {
		b := plannedXML(file, mode, time.Now(), mode == dailyMode, "PT5M", "PT2M")
		if !ownedAndEnabled(b, file, mode) || ownsXML(b, file, "bad") || ownsXML(b, file+".old", mode) {
			t.Fatal("task identity", mode)
		}
	}
}
