package main

import (
	"archive/zip"
	"bytes"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func fixture(t *testing.T, v string) manifest {
	t.Helper()
	var m manifest
	if json.Unmarshal([]byte(`{"manifestSchemaVersion":1,"database":{"minimumCompatibleMigration":"20260715113552","maximumCompatibleMigration":"20261211120000","backwardCompatibleWithPreviousApplication":false},"applicationRollback":{"allowed":false,"reason":"需前向修复"},"configuration":{"schemaVersion":2}}`), &m) != nil {
		t.Fatal("bad fixture")
	}
	m.Version = v
	m.Commit = fmt.Sprintf("%x", sha256.Sum256([]byte(v)))[:40]
	m.Built = "2026-12-29T02:00:00Z"
	return m
}
func zipOf(t *testing.T, data map[string]string) string {
	t.Helper()
	var b bytes.Buffer
	z := zip.NewWriter(&b)
	for k, v := range data {
		file, e := z.Create(k)
		if e != nil {
			t.Fatal(e)
		}
		if _, e = io.WriteString(file, v); e != nil {
			t.Fatal(e)
		}
	}
	if e := z.Close(); e != nil {
		t.Fatal(e)
	}
	return b.String()
}
func fixtureZip(t *testing.T, m manifest, defect string) string {
	t.Helper()
	mf, _ := json.Marshal(m)
	base, _ := json.Marshal(m.baseline)
	data := map[string]string{
		"backend/mrr-backend.jar": zipOf(t, map[string]string{"BOOT-INF/classes/static/index.html": "home", "BOOT-INF/classes/static/assets/index.js": "js"}),
		"frontend/index.html":     "home", "manifest.json": string(mf), "release-baseline.json": string(base), "VERSION": m.Version + "\n", "docs/user/index.html": "demo", "docs/internal/index.html": "demo",
		"runtime/nginx/nginx.exe": "fixture", "runtime/winsw/WinSW-x64.exe": "fixture", "runtime/SHA256SUMS": "test", "runtime/versions.json": "{}", "release-notes.md": "notes", "deploy/windows/install.ps1": "fixture",
	}
	if defect == "setup" || defect == "runtime" || defect == "jdbc" {
		addInstallFiles(t, data, defect)
	}
	switch defect {
	case "jdbc":
		driver, err := os.ReadFile(os.Getenv("MRR_TEST_DRIVER"))
		if err != nil {
			t.Fatal("no local test driver")
		}
		data["backend/mrr-backend.jar"] = zipOf(t, map[string]string{"BOOT-INF/classes/static/index.html": "home", "BOOT-INF/classes/static/assets/index.js": "app", "BOOT-INF/lib/postgresql-42.7.14.jar": string(driver)})
	case "jar":
		data["backend/mrr-backend.jar"] = zipOf(t, map[string]string{"test": "a"})
	case "case":
		data["MANIFEST.json"] = "extra"
	case "traversal":
		data["../escape.txt"] = "outside"
	case "version":
		data["VERSION"] = "1.0.0"
	case "baseline":
		data["release-baseline.json"] = "{}"
	case "missing":
		delete(data, "docs/user/index.html")
	case "invalid":
		data["manifest.json"] = "{}"
	}
	var lines []string
	for k, v := range data {
		lines = append(lines, fmt.Sprintf("%x  %s\n", sha256.Sum256([]byte(v)), k))
	}
	data["SHA256SUMS"] = strings.Join(lines, "")
	switch defect {
	case "tamper":
		data["frontend/index.html"] = "altered"
	case "extra":
		data["extra.bin"] = "extra"
	case "duplicate":
		data["SHA256SUMS"] += lines[0]
	case "empty":
		data["SHA256SUMS"] = ""
	}
	path := filepath.Join(t.TempDir(), "MRR 中文包.zip")
	mustWrite(t, path, zipOf(t, data))
	return path
}
func testPackage(t *testing.T, v string) candidate {
	p := fixtureZip(t, fixture(t, v), "")
	z, e := extractPackage(p, t.TempDir(), "", func(string) {})
	if e != nil {
		t.Fatal(e)
	}
	return z
}
func TestRejectZip(t *testing.T) {
	for _, d := range []string{"jar", "case", "traversal", "version", "baseline", "missing", "invalid", "tamper", "extra", "duplicate", "empty"} {
		t.Run(d, func(t *testing.T) {
			zip := fixtureZip(t, fixture(t, "1.2.18"), d)
			dir := filepath.Join(t.TempDir(), "stage")
			os.Mkdir(dir, 0700)
			if _, e := extractPackage(zip, dir, "", func(string) {}); e == nil {
				t.Fatal("unsafe zip accepted")
			}
			if _, e := os.Stat(filepath.Join(dir, "..", "escape.txt")); !os.IsNotExist(e) {
				t.Fatal("file outside root")
			}
		})
	}
}
func TestReleaseRules(t *testing.T) {
	old := fixture(t, "1.2.9")
	next := fixture(t, "1.2.10")
	if upgradeAllowed(next, old) != nil || upgradeAllowed(next, next) == nil || upgradeAllowed(old, next) == nil {
		t.Fatal("unsafe version order")
	}
	next.Config.Schema = 3
	if upgradeAllowed(next, old) == nil {
		t.Fatal("unknown schema")
	}
	next.Config.Schema = 2
	next.Database.Min = "20261214000000"
	next.Database.Max = "20261215000000"
	if upgradeAllowed(next, old) == nil {
		t.Fatal("migration range")
	}
	next.Rollback.Allowed = nil
	if next.valid() {
		t.Fatal("missing policy")
	}
}

type fakePC struct {
	foreignListener                                                 bool
	root                                                            string
	services                                                        map[string]service
	calls                                                           []string
	denied, locked, failStop, unhealthy, mismatch, occupied, refuse bool
}

func (p *fakePC) admin() bool                 { return !p.denied }
func (p *fakePC) service(name string) service { return p.services[name] }
func (p *fakePC) disk(string) uint64          { return 5 << 30 }
func (p *fakePC) testPort(port string, public bool) string {
	if p.idle(port) {
		return portFree
	}
	return portBusy
}
func (p *fakePC) portsOwned(snapshot) bool { return !p.foreignListener }
func (p *fakePC) idle(string) bool         { return !p.occupied }
func (p *fakePC) lock() (func(), error) {
	if p.locked {
		return nil, errors.New("locked")
	}
	p.locked = true
	return func() { p.locked = false }, nil
}
func (p *fakePC) reload(root string, on bool) error {
	if root != p.root {
		return errors.New("wrong root")
	}
	return nil
}
func (p *fakePC) control(root, name string, s service, on bool) error {
	if root != p.root || s != p.services[name] || !p.locked {
		return errors.New("wrong service")
	}
	if !on && p.failStop {
		return errors.New("stop denied")
	}
	if on {
		s.state = running
		s.pid = 12
	} else {
		s.state = stopped
		s.pid = 0
	}
	p.calls = append(p.calls, name+" "+s.state)
	p.services[name] = s
	return nil
}
func (p *fakePC) RoundTrip(r *http.Request) (*http.Response, error) {
	if r.URL.Hostname() != "127.0.0.1" || r.Method != "GET" {
		panic("unexpected request")
	}
	code, b := 200, "ok"
	switch r.URL.Path {
	case "/":
		x, _ := smallFile(filepath.Join(p.root, maintenanceFile))
		if strings.Contains(x, "503") {
			code = 503
		}
	case "/actuator/health":
		b = `{"status":"UP"}`
		if p.unhealthy {
			code = 503
			b = `{"status":"DOWN"}`
		}
	case "/actuator/info":
		m, _ := installed(p.root)
		v := m.Version
		if p.mismatch {
			v = "0.0.1"
		}
		b = fmt.Sprintf(`{"build":{"version":"%s"},"git":{"commit":{"id":"%s"}}}`, v, m.Commit)
	case "/healthz.txt":
	default:
		panic("unknown endpoint")
	}
	return &http.Response{StatusCode: code, Header: http.Header{}, Body: io.NopCloser(strings.NewReader(b))}, nil
}
func environment(t *testing.T) (*fakePC, task) {
	t.Helper()
	base, err := filepath.EvalSymlinks(t.TempDir())
	if err != nil {
		t.Fatal(err)
	}
	root := filepath.Join(base, "中文 测试目录")
	for _, d := range []string{"config/nginx", "staging", "releases", "current", "ops/services", "runtime/nginx"} {
		if e := os.MkdirAll(filepath.Join(root, d), 0700); e != nil {
			t.Fatal(e)
		}
	}
	mustWrite(t, filepath.Join(root, prodFile), `spring.config.import=optional:file:C:/MRR/secrets/application-secrets.properties
server.port=18045
server.address=127.0.0.1
management.server.port=18046
management.server.address=127.0.0.1
spring.datasource.url=jdbc:postgresql://127.0.0.1:5432/demo
spring.datasource.username=dummy`)
	mustWrite(t, filepath.Join(root, secretFile), "spring.datasource.password=synthetic\nJWT_SECRET_KEY=synthetic\naes.secret.key=synthetic\n")
	mustWrite(t, filepath.Join(root, maintenanceFile), "# maintenance disabled\r\n")
	mustWrite(t, filepath.Join(root, nginxFile), "listen 80 default_server;\ninclude maintenance.inc;")
	mustWrite(t, filepath.Join(root, "config/nginx/frontend-mode.inc"), "proxy_pass http://mrr_backend;")
	pc := &fakePC{root: root, services: map[string]service{backend: {state: stopped, root: root}, gateway: {state: stopped, root: root}}}
	original := localClient
	localClient = &http.Client{Transport: pc}
	t.Cleanup(func() { localClient = original })
	q := task{pc: pc, root: root, workload: func(task) TaskCheck {
		return TaskCheck{State: "clear", sampled: time.Now(), DatabaseCheck: "IDLE", Items: make([]WorkItem, workCount)}
	}, log: func(msg string) {
		if strings.Contains(msg, "synthetic") {
			t.Error("secret in output")
		}
	}, confirm: func(string) bool { return !pc.refuse }, wait: 0}
	return pc, q
}
func installedFixture(t *testing.T) (*fakePC, task) {
	t.Helper()
	pc, q := environment(t)
	q.chosen = testPackage(t, "1.2.17")
	if e := q.apply(deploy); e != nil {
		t.Fatal(e)
	}
	return pc, q
}
func TestOperations(t *testing.T) {
	pc, q := installedFixture(t)
	for _, op := range []string{pause, restart, stop, start} {
		if e := q.apply(op); e != nil {
			t.Fatal(op, e)
		}
		if readConfig(pc.root).maintenance != "开启" {
			t.Fatal("lost manual maintenance", op)
		}
	}
	for _, op := range []string{resume, restart, stop, start} {
		if e := q.apply(op); e != nil {
			t.Fatal(op, e)
		}
		if readConfig(pc.root).maintenance != "关闭" {
			t.Fatal("unexpected maintenance", op)
		}
	}
	q.chosen = testPackage(t, "1.2.18")
	if e := q.apply(deploy); e != nil {
		t.Fatal(e)
	}
	old, e := currentPath(pc.root, "previous")
	if e != nil || filepath.Base(old) != fixture(t, "1.2.17").dir() {
		t.Fatal("previous lost", e)
	}
	s := inspect(pc, pc.root)
	if !strings.Contains(s.summary(), "运行正常") || s.current.Version != "1.2.18" {
		t.Fatal(s.summary())
	}
	for _, n := range pc.calls {
		if !strings.HasPrefix(n, "MRR-") {
			t.Fatal("touched other service")
		}
	}
}
func TestRejectOrHalt(t *testing.T) {
	for _, scenario := range []string{"foreign", "denied", "locked", "stopFailure", "cancel", "unknown", "same", "hashChange", "port", "config", "previous"} {
		t.Run(scenario, func(t *testing.T) {
			pc, q := installedFixture(t)
			n := len(pc.calls)
			q.chosen = testPackage(t, "1.2.18")
			switch scenario {
			case "foreign":
				pc.services[backend] = service{root: t.TempDir(), state: running}
			case "denied":
				pc.denied = true
			case "locked":
				pc.locked = true
			case "stopFailure":
				pc.failStop = true
			case "cancel":
				pc.refuse = true
			case "unknown":
				pc.mismatch = true
			case "same":
				q.chosen = testPackage(t, "1.2.17")
			case "hashChange":
				mustWrite(t, q.chosen.Path, "changed")
			case "port":
				pc.occupied = true
			case "config":
				mustWrite(t, filepath.Join(pc.root, secretFile), "")
			case "previous":
				mustWrite(t, filepath.Join(pc.root, "previous/keep"), "existing")
			}
			if e := q.apply(deploy); e == nil {
				t.Fatal("unsafe operation accepted")
			}
			if m, e := installed(pc.root); e != nil || m.Version != "1.2.17" {
				t.Fatal("switched early", e)
			}
			if len(pc.calls) != n && scenario != "port" {
				t.Fatal("unexpected service change")
			}
			maint := readConfig(pc.root).maintenance
			if (scenario == "cancel" || scenario == "stopFailure" || scenario == "port") != (maint == "开启") {
				t.Fatal("wrong maintenance after failure", maint)
			}
		})
	}
}
func TestUnhealthyNoRollback(t *testing.T) {
	pc, q := installedFixture(t)
	q.chosen = testPackage(t, "1.2.18")
	q.confirm = func(string) bool { return true }
	q.log = func(s string) {
		if strings.Contains(s, "启动唯一") {
			pc.unhealthy = true
		}
	}
	if e := q.apply(deploy); e == nil || !strings.Contains(e.Error(), "健康检查超时") {
		t.Fatal("expected failure", e)
	}
	s := inspect(pc, pc.root)
	if s.config.maintenance != "开启" || s.current.Version != "1.2.18" || s.entry != "维护响应 503" {
		t.Fatal(s.summary())
	}
}
func TestNonemptyCurrentNotRemoved(t *testing.T) {
	pc, q := environment(t)
	p := filepath.Join(pc.root, "current", "keep")
	mustWrite(t, p, "keep")
	q.chosen = testPackage(t, "1.2.18")
	if e := q.apply(deploy); e == nil {
		t.Fatal("ordinary directory removed")
	}
	if b, _ := os.ReadFile(p); string(b) != "keep" {
		t.Fatal("lost existing files")
	}
}
func TestNoSensitiveValuesInView(t *testing.T) {
	pc, _ := environment(t)
	s := inspect(pc, pc.root)
	if strings.Contains(s.summary()+fmt.Sprint(s.config.display, s.config.issues), "synthetic") {
		t.Fatal("secret in view")
	}
	if !s.config.ready() || !strings.Contains(s.summary(), "等待首次部署") {
		t.Fatal(s.summary())
	}
}
