package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func fillPorts(v values, p portPlan) values {
	for i, k := range portKeys {
		v[k] = p[i]
	}
	return v
}
func TestSetupPortScope(t *testing.T) {
	if p, e := installPorts(setupInput()); e != nil || p != setupPorts {
		t.Fatal("legacy setup defaults")
	}
	for _, bad := range []string{"", "0", " 80", "80 ", "0080", "+80", "80.5", "-1", "65536", "8080;", "8080\nserver.port=1", "18045", "18046"} {
		v := fillPorts(setupInput(), portPlan{bad, "18045", "18046"})
		if _, e := validateEdits(v, nil, true); e == nil {
			t.Fatal("invalid", bad)
		}
	}
	v := setupInput()
	v[portKeys[0]] = "90"
	if _, e := validateEdits(v, nil, true); e == nil {
		t.Fatal("partial plan")
	}
	if _, e := validateEdits(fillPorts(values{}, setupPorts), nil, false); e == nil {
		t.Fatal("installed editor")
	}
	if _, e := validateEdits(values{"server.port": "9000"}, nil, false); e == nil {
		t.Fatal("raw keys")
	}
	if _, e := validateEdits(fillPorts(setupInput(), portPlan{"65535", "1", "6000"}), nil, true); e != nil {
		t.Fatal(e)
	}
}

type portFixture struct {
	*fakeInstaller
	checks int
	test   func(string, bool) string
}

func (p *portFixture) testPort(s string, public bool) string { p.checks++; return p.test(s, public) }
func TestInstallPortSuggestions(t *testing.T) {
	pc, q, _ := installFixture(t, "setup")
	f := &portFixture{fakeInstaller: pc}
	q.pc = f
	l := bridge(q)
	v := fillPorts(values{}, portPlan{"80", "8080", "18046"})
	f.test = func(s string, public bool) string {
		switch s {
		case "80":
			if !public {
				t.Fatal("gateway must check IPv4 wildcard")
			}
			return portBusy
		case "8081":
			return portDenied
		case "18046":
			if public {
				t.Fatal("management must be loopback")
			}
			return portDenied
		}
		return portFree
	}
	r, e := l.CheckInstallPorts(q.root, v)
	if e != nil || len(r) != 3 || r[0].Suggestion != "8088" || r[1].Suggestion != "" || r[2].Suggestion != "18048" || !freshTarget(q.root) {
		t.Fatal(r, e)
	}
	pc.denied = true
	if _, e = l.CheckInstallPorts(q.root, v); e == nil {
		t.Fatal("non-admin")
	}
	pc.denied = false
	if _, e = l.CheckInstallPorts(q.root+"2", v); e == nil {
		t.Fatal("wrong root")
	}
	if _, e = l.CheckInstallPorts(q.root, setupInput()); e == nil {
		t.Fatal("credentials sent")
	}
	pc.services[gateway] = service{root: q.root, state: stopped}
	if _, e = l.CheckInstallPorts(q.root, v); e == nil {
		t.Fatal("installed service")
	}
}
func TestCustomPortInstallation(t *testing.T) {
	pc, q, v := installFixture(t, "setup")
	selected := portPlan{"8088", "29001", "29002"}
	fillPorts(v, selected)
	f := &portFixture{fakeInstaller: pc}
	f.test = func(s string, public bool) string {
		if s == "8088" && public || !public && (s == "29001" || s == "29002") {
			return portFree
		}
		return portBusy
	}
	q.pc = f
	var message string
	q.confirm = func(s string) bool { message = s; return true }
	l := bridge(q)
	msg, e := l.Run("install", q.root, q.chosen.Hash, "", v)
	if e != nil || !strings.Contains(message, selected.summary()) || !strings.Contains(msg, selected.url()) || f.checks < 9 {
		t.Fatal(e, f.checks, msg)
	}
	c := readConfig(q.root)
	if !c.ready() || c.app != selected[1] || c.web != selected[0] || c.management != selected[2] {
		t.Fatal("incorrect installed ports")
	}
	for file, parts := range map[string][]string{
		nginxFile:             {"listen 8088 default_server;", "server 127.0.0.1:29001;"},
		prodFile:              {"server.address=127.0.0.1", "management.server.address=127.0.0.1", frontHealthKey + "=http://127.0.0.1:8088/healthz.txt"},
		"ops/mrrctl.ps1":      {"in 8088,29001,29002,5432)", "127.0.0.1:29002/actuator/health", "127.0.0.1:29002/actuator/info"},
		"ops/mrr-manager.ps1": {"Start-Process 'http://127.0.0.1:8088/'", "127.0.0.1:29002/actuator/health"},
		"ops/nginxctl.ps1":    {"-LocalPort 8088 -State Listen"},
	} {
		s, e := smallFile(filepath.Join(q.root, file))
		if e != nil || strings.Contains(s, "@webPort") || strings.Contains(s, "@appPort") || strings.Contains(s, "@managementPort") {
			t.Fatal(file, e)
		}
		for _, part := range parts {
			if !strings.Contains(s, part) {
				t.Fatal(file, part)
			}
		}
	}
	if e = q.apply(restart); e != nil {
		t.Fatal(e)
	}
	if c2 := readConfig(q.root); c2.app != c.app || c2.web != c.web || c2.management != c.management {
		t.Fatal("ports changed on restart")
	}
}
func TestSetupPortRace(t *testing.T) {
	pc, q, v := installFixture(t, "setup")
	f := &portFixture{fakeInstaller: pc}
	q.pc = f
	f.test = func(s string, _ bool) string {
		if f.checks > 3 && s == "28045" {
			return portBusy
		}
		return portFree
	}
	fillPorts(v, portPlan{"8080", "28045", "28046"})
	if e := q.install(v); e == nil || !strings.Contains(e.Error(), "28045") || pc.registered != 0 || !freshTarget(q.root) || pc.scheduled {
		t.Fatal(e)
	}
}
func TestSetupRejectsUnknownTemplate(t *testing.T) {
	p := portPlan{"8080", "28045", "28046"}
	valid := "upstream mrr_backend {\r\n server 127.0.0.1:18045;\r\n}\r\n listen 80 default_server;\r\n"
	for _, s := range []string{valid + "listen 80 default_server;", strings.Replace(valid, "18045", "9000", 1), strings.Replace(valid, "listen", " #listen", 1)} {
		if _, e := p.renderGateway(s); e == nil {
			t.Fatal("accepted unsupported gateway")
		}
	}
	if _, e := p.renderProduction("server.port=18045", values{}); e == nil {
		t.Fatal("missing production fields")
	}
	src := filepath.Join(t.TempDir(), "nginxctl.ps1")
	if err := os.WriteFile(src, []byte("unknown"), 0600); err != nil {
		t.Fatal(err)
	}
	if p.copyTool(src, src+".tmp") == nil {
		t.Fatal("script drift")
	}
}

func TestSetupPortsInDiagnostics(t *testing.T) {
	pc, q, _ := installFixture(t, "setup")
	f := &portFixture{fakeInstaller: pc}
	f.test = func(port string, public bool) string {
		if public && port == "28111" {
			return portBusy
		}
		return portFree
	}
	q.pc = f
	d := scanBridge(q)
	r, e := d.Diagnose(ScanRequest{Root: q.root, Ports: fillPorts(values{}, portPlan{"28111", "28112", "28113"})})
	if e != nil || !r.Fresh || f.checks != 3 {
		t.Fatal(e, f.checks)
	}
	checkLevel(t, r, "NET-01", "fail")
	checkLevel(t, r, "NET-02", "ok")
	checkLevel(t, r, "NET-03", "ok")
	if strings.Contains(r.Text, "28111") || strings.Contains(r.Text, "28112") || strings.Contains(r.Text, "28113") {
		t.Fatal("custom port leaked in TXT")
	}
}
func TestLateConflictKeepsPackage(t *testing.T) {
	pc, q, v := installFixture(t, "setup")
	f := &portFixture{fakeInstaller: pc}
	f.test = func(port string, public bool) string {
		if f.checks > 6 && public {
			return portBusy
		}
		return portFree
	}
	q.pc = f
	l := bridge(q)
	if _, e := l.Run("install", q.root, q.chosen.Hash, "", v); e == nil || l.job.chosen.Hash != q.chosen.Hash || !freshTarget(q.root) || pc.registered != 0 {
		t.Fatal("unsafe retry", e)
	}
}
