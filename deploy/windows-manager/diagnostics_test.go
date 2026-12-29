package main

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func checkLevel(t *testing.T, r Scan, code, expected string) {
	t.Helper()
	for _, row := range r.Items {
		if row.Code == code {
			if row.Level != expected {
				t.Fatalf("%s: got %s, want %s", code, row.Level, expected)
			}
			return
		}
	}
	t.Fatal("missing check", code)
}
func scanBridge(q task) *Desktop {
	d := &Desktop{}
	d.live = bridge(q)
	d.live.busy = &d.busy
	d.localChecks = func(string, string) localFacts {
		return localFacts{path: true, volume: true, java: true, task: "clear"}
	}
	return d
}
func TestScanAndReportPrivacy(t *testing.T) {
	pc, q := installedFixture(t)
	d := scanBridge(q)
	request := ScanRequest{Root: q.root, Scenario: "host-unsafe", Java: "203.0.113.44", DBChecked: true}
	r, e := d.Diagnose(request)
	if e != nil || r.Fresh || r.Demo || r.Text == "" {
		t.Fatal(e)
	}
	checkLevel(t, r, "SVC-01", "ok")
	checkLevel(t, r, "DB-01", "skip")
	checkLevel(t, r, "VER-02", "ok")
	for _, v := range []string{q.root, "host-unsafe", "203.0.113.44", "synthetic", "127.0.0.1", q.chosen.Path, "dummy", "jdbc:", "password", "SECRET"} {
		if strings.Contains(r.Text, v) {
			t.Fatal("raw value in report")
		}
	}
	var path string
	d.saveAs = func(name string) (string, error) { return path, nil }
	if ok, e := d.SaveReport("forged"); ok || e == nil {
		t.Fatal("unrecognized report ID")
	}
	if ok, e := d.SaveReport(r.ID); ok || e != nil {
		t.Fatal("cancelled export", e)
	}
	path = filepath.Join(t.TempDir(), "check.cmd")
	if ok, e := d.SaveReport(r.ID); ok || e == nil {
		t.Fatal("non-text extension")
	}
	path = filepath.Join(t.TempDir(), "check.txt")
	if ok, e := d.SaveReport(r.ID); !ok || e != nil {
		t.Fatal(e)
	}
	if !exactFile(path, r.Text) {
		t.Fatal("report differs from preview")
	}
	if ok, e := d.SaveReport(r.ID); ok || e == nil {
		t.Fatal("overwrote file")
	}
	d.busy.Lock()
	if _, e := d.Diagnose(request); e != errBusy {
		t.Fatal(e)
	}
	if _, e := d.SaveReport(r.ID); e != errBusy {
		t.Fatal(e)
	}
	d.busy.Unlock()
	pc.denied = true
	newer, e := d.Diagnose(request)
	if e != nil {
		t.Fatal(e)
	}
	checkLevel(t, newer, "ENV-01", "warn")
	if _, e := d.SaveReport(r.ID); e == nil {
		t.Fatal("expired report exported")
	}
	if _, e := d.Diagnose(ScanRequest{Root: "other"}); e == nil {
		t.Fatal("changed root accepted")
	}
}
func TestInspectionModes(t *testing.T) {
	s := snapshot{root: "test", back: service{state: running, root: "test"}, gate: service{state: running, root: "test"}, identity: "不一致", health: "未核实", entry: "探针未通过", disk: 1}
	s.current.Version = "1.0.0"
	s.config.issues = []string{"secret-config-data"}
	s.config.maintenance = "关闭"
	r := Scan{}
	r.runtimeChecks(s)
	for _, code := range []string{"APP-01", "APP-02", "CFG-01", "VER-02", "ENV-04"} {
		checkLevel(t, r, code, "fail")
	}
	if strings.Contains(r.render(), "secret-config-data") {
		t.Fatal("included raw reason")
	}
	s.config.maintenance = "开启"
	s.entry = "维护响应 503"
	r = Scan{}
	r.runtimeChecks(s)
	checkLevel(t, r, "APP-02", "ok")
	s.back.state = stopped
	s.gate.state = stopped
	r = Scan{}
	r.runtimeChecks(s)
	for _, code := range []string{"APP-01", "APP-02", "VER-02", "SVC-02", "SVC-03"} {
		checkLevel(t, r, code, "skip")
	}
	s.back.state = running
	r = Scan{}
	r.runtimeChecks(s)
	checkLevel(t, r, "SVC-02", "fail")
}
func TestFreshScanShowsAllBlockers(t *testing.T) {
	pc, q := environment(t)
	pc.root = filepath.Join(t.TempDir(), "fresh")
	q.root = pc.root
	pc.occupied = true
	for _, id := range []string{backend, gateway} {
		pc.services[id] = service{state: "未安装"}
	}
	d := scanBridge(q)
	d.localChecks = func(string, string) localFacts { return localFacts{task: "conflict"} }
	r, e := d.Diagnose(ScanRequest{Root: q.root, Installed: true, DBChecked: true})
	if e != nil || !r.Fresh {
		t.Fatal(e)
	}
	for _, code := range []string{"ENV-02", "ENV-03", "ENV-05", "ENV-06", "NET-01", "NET-02", "NET-03"} {
		checkLevel(t, r, code, "fail")
	}
	checkLevel(t, r, "DB-01", "skip")
	checkLevel(t, r, "PKG-01", "skip")
	if _, e := os.Stat(q.root); !os.IsNotExist(e) {
		t.Fatal("created target")
	}
}

type recordedDB struct {
	*fakeInstaller
	calls int
	err   error
}

func (p *recordedDB) database(java, stage, tmp string, v values) error {
	p.calls++
	return p.err
}
func TestExplicitReadOnlyVerification(t *testing.T) {
	pc, q, v := installFixture(t, "setup")
	probe := &recordedDB{fakeInstaller: pc}
	q.pc = probe
	approved := false
	q.confirm = func(msg string) bool {
		if strings.Contains(msg, v[dbPass]) || strings.Contains(msg, v[dbUser]) || !strings.Contains(msg, q.chosen.Hash) {
			t.Fatal("invalid confirmation")
		}
		return approved
	}
	d := scanBridge(q)
	request := ScanRequest{Root: q.root}
	if _, e := d.Diagnose(request); e != nil || probe.calls != 0 {
		t.Fatal("unexpected database call", e)
	}
	run := func(hash string) (Finding, error) {
		in := values{javaKey: v[javaKey], jdbcKey: v[jdbcKey], dbPass: v[dbPass], dbUser: v[dbUser]}
		result, e := d.live.ValidateDatabase(q.root, hash, in)
		if len(in) > 0 {
			t.Fatal("request not cleared")
		}
		return result, e
	}
	if _, e := run("wrong"); e == nil {
		t.Fatal("stale package accepted")
	}
	if row, e := run(q.chosen.Hash); row.Code != "" || e != nil || probe.calls != 0 {
		t.Fatal("ignored cancellation", e)
	}
	approved = true
	pc.denied = true
	if _, e := run(q.chosen.Hash); e == nil || probe.calls != 0 {
		t.Fatal("unprivileged probe")
	}
	pc.denied = false
	if row, e := run(q.chosen.Hash); row.Level != "ok" || e != nil || probe.calls != 1 {
		t.Fatal(row, e)
	}
	r, e := d.Diagnose(request)
	if e != nil {
		t.Fatal(e)
	}
	checkLevel(t, r, "DB-01", "ok")
	if _, e = os.Stat(q.root); !os.IsNotExist(e) || pc.registered != 0 || pc.scheduled || pc.locked {
		t.Fatal("changed installation")
	}
	if paths, _ := filepath.Glob(filepath.Join(filepath.Dir(q.root), ".mrr-db-check-*")); len(paths) > 0 {
		t.Fatal("temporary files retained")
	}
	for _, reason := range []error{errDBAccess, errDBTables, errDBSystem, errDBVersion, errors.New("leaked-secret")} {
		row := databaseFinding(reason)
		if row.Level != "fail" || strings.Contains(row.Detail+row.Advice, "leaked-secret") {
			t.Fatal("unsafe classification")
		}
	}
	probe.err = errDBTables
	if row, e := run(q.chosen.Hash); e != nil || row.Level != "fail" || probe.calls != 2 {
		t.Fatal(row, e)
	}
	mustWrite(t, q.chosen.Path, "changed")
	if _, e := run(q.chosen.Hash); e == nil || probe.calls != 2 {
		t.Fatal("modified package used")
	}
	r, _ = d.Diagnose(request)
	checkLevel(t, r, "PKG-01", "fail")
	checkLevel(t, r, "DB-01", "skip")
}
