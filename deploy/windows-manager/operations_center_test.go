package main

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestDrainGates(t *testing.T) {
	for _, scenario := range []string{"busy", "late", "cancel", "manual", "becameBusy", "recordDenied"} {
		t.Run(scenario, func(t *testing.T) {
			pc, q := installedFixture(t)
			pc.calls = nil
			tries, confirmations := 0, 0
			q.workload = func(task) TaskCheck {
				tries++
				check := TaskCheck{State: "clear", DatabaseCheck: "IDLE", Items: make([]WorkItem, workCount), sampled: time.Now()}
				if scenario == "busy" || scenario == "late" && tries > 1 || scenario == "becameBusy" && tries >= 3 {
					check.Items[7].InFlight = 1
					return check
				}
				if scenario == "late" {
					return check
				}
				check.sampled = check.sampled.Add(-time.Minute)
				return check
			}
			q.confirm = func(m string) bool {
				if strings.Contains(m, "/2）") {
					confirmations++
				}
				if strings.Contains(m, "2/2）") && scenario == "recordDenied" {
					pc.denied = true
				}
				return !(strings.Contains(m, "2/2）") && scenario == "cancel")
			}
			err := q.apply(stop)
			pc.denied = false
			rows, e := bridge(q).Exceptions(q.root)
			if e != nil {
				t.Fatal(e)
			}
			if scenario == "manual" {
				view, probeErr := bridge(q).Workload(q.root)
				if probeErr != nil || len(view.Previous) != 3 || view.Previous[2].Phase != "例外复核" {
					t.Fatal("missing timestamps")
				}
				if err != nil || confirmations != 2 || tries != 4 || len(pc.calls) != 2 || len(rows) != 1 || rows[0].Action != stop {
					t.Fatalf("exception %v calls %v rows %v checks %d", err, pc.calls, rows, tries)
				}
			} else if err == nil || len(pc.calls) > 0 || len(rows) != 0 {
				t.Fatal("stop should have failed closed", err, pc.calls)
			}
			if scenario != "busy" && scenario != "manual" && readConfig(q.root).maintenance != "开启" {
				t.Fatal("lost maintenance")
			}
		})
	}
}
func TestSingleServiceRecovery(t *testing.T) {
	for _, id := range []string{backend, gateway} {
		pc, q := installedFixture(t)
		pc.calls = nil
		pc.services[id] = service{root: q.root, state: stopped}
		l := bridge(q)
		pc.occupied = true
		if _, err := l.RecoverService(q.root, id); err == nil {
			t.Fatal("occupied port")
		}
		pc.occupied = false
		if _, err := l.RecoverService(q.root, "other"); err == nil {
			t.Fatal("unbound service")
		}
		i, err := l.Incident(q.root)
		if err != nil || i.Action != id {
			t.Fatal(i, err)
		}
		l.job.confirm = func(string) bool { pc.occupied = true; return true }
		if _, err = l.RecoverService(q.root, id); err == nil || len(pc.calls) > 0 {
			t.Fatal("changed after confirm")
		}
		pc.occupied = false
		l.job.confirm = q.confirm
		if _, err = l.RecoverService(q.root, id); err != nil || len(pc.calls) != 1 || pc.calls[0] != id+" "+running || readConfig(q.root).maintenance != "开启" {
			t.Fatal(id, err, pc.calls)
		}
	}
}
func TestInstallIncident(t *testing.T) {
	pc, q, v := installFixture(t, "setup")
	pc.reject = gateway
	if q.install(v) == nil {
		t.Fatal("expected interrupted installation")
	}
	i, err := bridge(q).Incident(q.root)
	if err != nil || i.Level != "fail" || i.Action != "" || !strings.Contains(i.Title, "首装") {
		t.Fatal(i, err)
	}
}
func TestTaskRowsAndArchiveSafety(t *testing.T) {
	var lines []string
	for i := range workCount {
		lines = append(lines, fmt.Sprintf("%d|0|0|", i))
	}
	lines[1] = "1|1|0|2026-12-29 09:50:36"
	if parseWorkload(strings.Join(lines, "\n"), time.Now()).State != "busy" {
		t.Fatal("paused OCR")
	}
	lines[2] = "2|0|-2|"
	if parseWorkload(strings.Join(lines, "\n"), time.Now()).State != "unknown" {
		t.Fatal("bad count")
	}
	_, q := installedFixture(t)
	l := bridge(q)
	if readWorkload(q).State != "unknown" {
		t.Fatal("missing credentials")
	}
	if _, err := l.ArchiveAction(q.root, "drill", "../", ""); err == nil {
		t.Fatal("unsafe ID")
	}
	if q.drill(q.root, Archive{External: true}) == nil {
		t.Fatal("external trial")
	}
	if _, err := l.ArchiveAction(q.root, "register", "", "bad"); err == nil {
		t.Fatal("bad digest")
	}
	if _, err := l.ArchiveAction(q.root, "restore", "", ""); err == nil {
		t.Fatal("unsupported restore")
	}
}

// Opt in only for the synthetic loopback fixture. Never use operational credentials.
func TestIsolatedOperations(t *testing.T) {
	bin, port, pw := os.Getenv("MRR_TEST_PGBIN"), os.Getenv("MRR_TEST_EPHEMERAL_PORT"), os.Getenv("MRR_TEST_EPHEMERAL_SECRET")
	if bin == "" || port == "" || pw == "" {
		t.Skip("disposable PG16 fixture required")
	}
	_, q := installedFixture(t)
	q.pg.bin = bin
	q.workload = readWorkload
	prod := filepath.Join(q.root, prodFile)
	data, _ := os.ReadFile(prod)
	mustWrite(t, prod, strings.Replace(string(data), ":5432/demo", ":"+port+"/demo", 1))
	var pass string
	for _, role := range []string{"mrr_ops_read", "mrr_ops_backup"} {
		pass += "127.0.0.1:" + port + ":demo:" + role + ":" + pw + "\n"
	}
	if err := writeNew(filepath.Join(q.root, "secrets", "manager.pgpass"), pass); err != nil {
		t.Fatal(err)
	}
	l := bridge(q)
	if _, e := l.ProbeConfiguredDB(q.root); e != nil {
		t.Fatal(e)
	}
	d, _ := readDuty("")
	d.Rules.Database = true
	pair, _ := readPair(q.root)
	d.Grants, _ = watchTargets(pair, d.Rules)
	d.dependencies(q, true)
	if d.Probes[0].State != "通过" || d.Probes[4].ID != "ocr" || !strings.Contains(d.Probes[4].Note, "暂停 1") {
		t.Fatal("scheduled read-only evidence", d.Probes)
	}
	w, err := l.Workload(q.root)
	if err != nil || w.State != "busy" || len(w.Items) != workCount || w.Items[1].Queued != 1 || w.Items[7].InFlight != 1 {
		t.Fatal(w, err)
	}
	action := func(op, id, digest string) {
		t.Helper()
		if _, err := l.ArchiveAction(q.root, op, id, digest); err != nil {
			t.Fatal(op, err)
		}
	}
	first := func() Archive {
		t.Helper()
		a, e := l.Archives(q.root)
		if e != nil || len(a) == 0 {
			t.Fatal(e)
		}
		return a[0]
	}
	action("create", "", "")
	a := first()
	if a.Hash == "" || a.Checked == "" || a.Drill != "" {
		t.Fatal(a)
	}
	if _, err = l.ArchiveAction(q.root, "verify", a.ID, strings.Repeat("0", 64)); err == nil || first().Problem == "" {
		t.Fatal("incorrect digest accepted")
	}
	action("verify", a.ID, a.Hash)
	action("drill", a.ID, "")
	if first().Drill == "" {
		t.Fatal("drill missing")
	}
	dir, err := archiveDir(q.root, false)
	files, _ := filepath.Glob(filepath.Join(dir, ".drill-*"))
	if err != nil || len(files) > 0 {
		t.Fatal("trial not cleaned up")
	}
	l.pickArchive = func() (string, error) { return a.file(dir), nil }
	action("register", "", a.Hash)
	evidence := backupProof(q.root, time.Now())
	if evidence.External != 1 || !evidence.Same || evidence.Generated != a.Time || evidence.Drill == "" || evidence.Checked == "" {
		t.Fatal("inconsistent backup timestamps", evidence)
	}
	d.Rules.Limits = true
	d.Probes = nil
	d.storage(q.root, time.Now().Add(25*time.Hour))
	if d.Probes[len(d.Probes)-2].State != "异常" || d.Probes[len(d.Probes)-1].State != "通过" {
		t.Fatal("independent limits", d.Probes)
	}
	rows, err := l.Archives(q.root)
	if err != nil || len(rows) != 2 {
		t.Fatal("registration", err)
	}
	for _, row := range rows {
		if row.External {
			if _, err = l.ArchiveAction(q.root, "drill", row.ID, ""); err == nil {
				t.Fatal("external trial")
			}
		}
	}
	if err = os.WriteFile(a.file(dir), []byte("tampered"), 0600); err != nil {
		t.Fatal(err)
	}
	if _, err = l.ArchiveAction(q.root, "drill", a.ID, ""); err == nil {
		t.Fatal("tampering")
	}
	plan := planState{Mode: dailyMode, Root: q.root, Grant: strings.Repeat("b", 64)}
	if plan.scheduledDump(q) == nil || !plan.Revoked {
		t.Fatal("changed backup target accepted")
	}
	if rows, e := l.Archives(q.root); e != nil || len(rows) != 2 {
		t.Fatal("wrote unauthorized backup")
	}
	target, e := backupTarget(q)
	if e != nil {
		t.Fatal(e)
	}
	plan.Grant = dbGrant(target)
	plan.Revoked = false
	if e = plan.scheduledDump(q); e != nil {
		t.Fatal("scheduled backup", e)
	}
	rows, e = l.Archives(q.root)
	if e != nil || len(rows) != 3 {
		t.Fatal("scheduled archive missing", e)
	}
	found := false
	for _, r := range rows {
		if !r.External && r.ID != a.ID && validHash(r.Hash) && r.Checked != "" && r.Problem == "" {
			found = true
		}
	}
	if !found {
		t.Fatal("scheduled dump was not verified")
	}
	plan.Enabled, plan.Clock, plan.Weekday, plan.Keep = true, "02:00", 7, 1
	if err = plan.scheduledDump(q); err != nil || plan.Cleanup != "" {
		t.Fatal("first rolling backup", err, plan.Cleanup)
	}
	// IDs are second-granular. Production invocations run on distinct dates.
	time.Sleep(1100 * time.Millisecond)
	if err = plan.scheduledDump(q); err != nil || plan.Cleanup != "" || plan.Removed != 1 {
		t.Fatal("second rolling backup", err, plan.Cleanup, plan.Removed)
	}
	rows, err = l.Archives(q.root)
	if err != nil || len(rows) != 4 {
		t.Fatal("unexpected evidence", err, len(rows))
	}
	remaining := 0
	for _, item := range rows {
		if item.Rolling {
			remaining++
			if _, e = q.verifyArchive(item.file(dir), item, ""); e != nil {
				t.Fatal("remaining archive failed", e)
			}
		}
	}
	if remaining != 1 {
		t.Fatal("wrong retained count")
	}
	if c := q.backupSpace(); c.Size <= 0 || c.Database == 0 || c.Free == 0 {
		t.Fatal("no estimate")
	}
}

func TestPendingWorkloadTarget(t *testing.T) {
	_, q := installedFixture(t)
	if err := writeNew(filepath.Join(q.root, "secrets", "manager.pgpass"), "synthetic"); err != nil {
		t.Fatal(err)
	}
	for _, db := range []string{"nextdb", "finaldb"} {
		s, e := q.openEditor()
		if e != nil {
			t.Fatal(e)
		}
		if e = q.save(s, values{jdbcKey: "jdbc:postgresql://127.0.0.1:5432/" + db}); e != nil {
			t.Fatal(e)
		}
		target, e := q.target("mrr_ops_read")
		if e != nil || target.db != "demo" {
			t.Fatal("must keep original target", e)
		}
	}
	if q.apply(restart) != nil {
		t.Fatal("restart failed")
	}
	if target, e := q.target("mrr_ops_read"); e != nil || target.db != "finaldb" {
		t.Fatal("restart did not accept target", e)
	}
	if _, e := q.target("postgres"); e == nil {
		t.Fatal("non-dedicated role accepted")
	}
}
func TestRejectUnsafeRecovery(t *testing.T) {
	pc, q := installedFixture(t)
	pc.calls = nil
	pc.services[gateway] = service{root: q.root, state: stopped}
	l := bridge(q)
	for _, condition := range []string{"denied", "version", "foreign", "unfinished"} {
		pc.denied = condition == "denied"
		pc.mismatch = condition == "version"
		pc.services[gateway] = service{root: q.root, state: stopped}
		if condition == "foreign" {
			pc.services[gateway] = service{root: t.TempDir(), state: stopped}
		}
		if condition == "unfinished" {
			if e := markSetup(q.root, "首次部署"); e != nil {
				t.Fatal(e)
			}
		}
		if _, e := l.RecoverService(q.root, gateway); e == nil || len(pc.calls) != 0 {
			t.Fatal(condition, "unsafe service recovery")
		}
	}
}

func TestFreshCheckFromSameBuildRequired(t *testing.T) {
	m := manifest{Version: "1.2.20", Commit: strings.Repeat("b", 40)}
	now := time.Now()
	for _, phase := range []string{"IDLE", "PREFLIGHT", "RUNNING", "CANCELLING", "UNKNOWN", "COMPLETED", ""} {
		body := []byte(fmt.Sprintf(`{"build":{"version":"1.2.20"},"git":{"commit":{"id":"bbbbbbb"}},"databaseCheck":{"phase":%q,"sampledAt":%d}}`, phase, now.UnixMilli()))
		full := strings.Replace(string(body), `"id":"bbbbbbb"`, `"id":{"full":"`+m.Commit+`","abbrev":"bbbbbbb"}`, 1)
		mismatch := strings.Replace(full, `"abbrev":"bbbbbbb"`, `"abbrev":"aaaaaaa"`, 1)
		want := phase
		if phase == "" || phase == "COMPLETED" {
			want = "UNKNOWN"
		}
		if checkPhase(m, []byte(full), now, now) != want || checkPhase(m, []byte(mismatch), now, now) != "UNKNOWN" ||
			checkPhase(m, body, now, now) != want || checkPhase(m, body, now.Add(time.Millisecond), now.Add(time.Second)) != "UNKNOWN" ||
			checkPhase(m, body, now.Add(-time.Second), now.Add(-time.Millisecond)) != "UNKNOWN" ||
			checkPhase(manifest{Version: m.Version, Commit: strings.Repeat("a", 40)}, body, now, now) != "UNKNOWN" {
			t.Fatal(phase)
		}
	}
}
func TestCheckNeverAuthorizesEarlyStop(t *testing.T) {
	for _, phase := range []string{"PREFLIGHT", "RUNNING", "CANCELLING", "UNKNOWN", "", "IDLE"} {
		t.Run(phase, func(t *testing.T) {
			pc, q := installedFixture(t)
			pc.calls = nil
			items := make([]WorkItem, workCount)
			q.workload = func(task) TaskCheck {
				return TaskCheck{State: "clear", DatabaseCheck: phase, Items: items, sampled: time.Now()}
			}
			q.confirm = func(msg string) bool { return !strings.Contains(msg, "任务状态未知") }
			if phase == "IDLE" {
				if q.checkTasks().State != "clear" {
					t.Fatal("idle")
				}
				items[workCount-1].InFlight = 1
			}
			if phase == "" || phase == "UNKNOWN" {
				if q.checkTasks().State != "unknown" {
					t.Fatal("missing observation")
				}
			} else if q.checkTasks().State != "busy" {
				t.Fatal("in flight")
			}
			if q.apply(stop) == nil || len(pc.calls) > 0 {
				t.Fatal("stopped prematurely")
			}
		})
	}
}
