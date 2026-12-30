package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

var testNext = portPlan{"8088", "28145", "28146"}

func switchFixture(t *testing.T) (*fakeInstaller, task, *Live) {
	pc, q, v := installFixture(t, "setup")
	if e := q.install(v); e != nil {
		t.Fatal(e)
	}

	q.confirm = func(string) bool { return true }
	pc.calls = nil
	return pc, q, bridge(q)
}
func TestInstalledPortChange(t *testing.T) {
	pc, q, l := switchFixture(t)
	old, _ := readPortFiles(q.root)
	secret, _ := readPair(q.root)
	f := &portFixture{fakeInstaller: pc, test: func(s string, pub bool) string {
		if s == "8080" {
			return portBusy
		}
		if s == "18045" || s == "18046" {
			t.Error("unchanged ports probed")
		}
		return portFree
	}}
	l.job.pc = f
	rows, e := l.CheckPortChange(q.root, setupPorts.fields(), portPlan{"8080", "18045", "18046"}.fields())
	if e != nil || rows[0].Suggestion != "8081" || rows[1].State != "保持不变" {
		t.Fatal(rows, e)
	}
	if _, e = l.ChangePorts(q.root, setupPorts.fields(), testNext.fields(), ""); e != nil {
		t.Fatal(e)
	}
	s := l.status()
	if s.Maintenance != "开启" || s.PortChange == "" || s.PreviousPorts[portKeys[0]] != "80" || s.Web != "8088" || s.Business != "28145" || s.Management != "28146" || len(pc.calls) != 4 || s.Denied["save"] == "" || s.Denied["deploy"] == "" {
		t.Fatal(s.Maintenance, s.PortChange, pc.calls)
	}
	got, _ := readPortFiles(q.root)
	for i, k := range []string{"127.0.0.1:8088/healthz.txt", "127.0.0.1:28145;", "127.0.0.1:28146/actuator/info", "-LocalPort 8088 ", "127.0.0.1:8088/'"} {
		if !strings.Contains(got[i], k) {
			t.Fatal(i)
		}
	}
	if pair, _ := readPair(q.root); pair.secret != secret.secret {
		t.Fatal("changed credentials")
	}
	l.job.pc = pc
	if _, e = l.ChangePorts(q.root, nil, nil, s.PortChange); e != nil {
		t.Fatal(e)
	}
	if after, e := readPortFiles(q.root); after != old || e != nil || activePortRecord(q.root) {
		t.Fatal("restore")
	}
	if l.status().Maintenance != "开启" {
		t.Fatal("reopened")
	}
}
func TestPortAcceptanceThenAnotherChange(t *testing.T) {
	_, q, l := switchFixture(t)
	pair, _ := readPair(q.root)
	x := evidence{ReviewView: ReviewView{ID: newID(), State: "accepted", Keys: []string{"logging.level.root"}}, Digest: fingerprint(pair)}
	x.Time = recordTime(x.ID)
	if e := x.save(q.root); e != nil {
		t.Fatal(e)
	}
	for _, p := range [][2]portPlan{{setupPorts, testNext}, {testNext, setupPorts}} {
		if _, e := l.ChangePorts(q.root, p[0].fields(), p[1].fields(), ""); e != nil {
			t.Fatal(e)
		}
		if reviewBlocked(q.root) {
			t.Fatal("acceptance drift")
		}
		pc := q.pc.(*fakeInstaller)
		pc.foreignListener = true
		if q.apply(resume) == nil || !activePortRecord(q.root) {
			t.Fatal("resumed without listener ownership")
		}
		pc.foreignListener = false
		if e := q.apply(resume); e != nil || activePortRecord(q.root) {
			t.Fatal(e)
		}
	}
}
func TestPortGuardRails(t *testing.T) {
	pc, q, l := switchFixture(t)
	attempt := func() {
		t.Helper()
		if _, e := l.ChangePorts(q.root, setupPorts.fields(), testNext.fields(), ""); e == nil || len(pc.calls) > 0 {
			t.Fatal("not blocked", e, pc.calls)
		}
	}
	pc.denied = true
	attempt()
	pc.denied = false
	pc.locked = true
	attempt()
	pc.locked = false
	pc.foreignListener = true
	attempt()
	pc.foreignListener = false
	pc.occupied = true
	attempt()
	pc.occupied = false
	l.job.workload = func(task) TaskCheck {
		return TaskCheck{State: "busy", DatabaseCheck: "IDLE", Items: make([]WorkItem, workCount), sampled: time.Now()}
	}
	attempt()
	l.job.workload = q.workload
	if _, e := l.ChangePorts(q.root+"other", setupPorts.fields(), testNext.fields(), ""); e == nil {
		t.Fatal("root")
	}
	if _, e := l.ChangePorts(q.root, setupPorts.fields(), setupPorts.fields(), ""); e == nil {
		t.Fatal("same")
	}
	if _, e := l.ChangePorts(q.root, setupPorts.fields(), portPlan{"9001", "9001", "0"}.fields(), ""); e == nil {
		t.Fatal("invalid")
	}
	l.job.confirm = func(string) bool { return false }
	if s, e := l.ChangePorts(q.root, setupPorts.fields(), testNext.fields(), ""); e != nil || s != "cancelled" || activePortRecord(q.root) {
		t.Fatal("cancel")
	}
	l.job.confirm = func(string) bool {
		_ = os.WriteFile(filepath.Join(q.root, "ops", "mrrctl.ps1"), []byte("external"), 0600)
		return true
	}
	attempt()
}
func TestInterruptedPorts(t *testing.T) {
	_, q, l := switchFixture(t)
	r, e := q.planChange(inspect(q.pc, q.root), setupPorts, testNext)
	if e != nil {
		t.Fatal(e)
	}
	if e = q.apply(stop); e != nil {
		t.Fatal(e)
	}
	if r.backup(q.root) != nil || r.activate(q.root) != nil {
		t.Fatal("backup")
	}
	dest, _ := r.target()
	if os.WriteFile(filepath.Join(q.root, prodFile), []byte(dest[0]), 0600) != nil {
		t.Fatal("fixture")
	}
	if e = q.apply(start); e == nil {
		t.Fatal("started incomplete files")
	}
	if _, e = l.ChangePorts(q.root, nil, nil, r.ID); e != nil {
		t.Fatal(e)
	}
	if now, _ := readPortFiles(q.root); now != r.Before {
		t.Fatal("incomplete recovery")
	}
}
func TestPortTamperAndStopped(t *testing.T) {
	_, q, l := switchFixture(t)
	if e := q.apply(stop); e != nil {
		t.Fatal(e)
	}
	if _, e := l.ChangePorts(q.root, setupPorts.fields(), testNext.fields(), ""); e != nil {
		t.Fatal(e)
	}
	id := l.status().PortChange
	if e := os.WriteFile(filepath.Join(q.root, "secrets", "manager-ports-"+id+".json"), []byte("corrupt"), 0600); e != nil {
		t.Fatal(e)
	}
	if _, e := l.ChangePorts(q.root, nil, nil, id); e == nil {
		t.Fatal("tampered")
	}
	if q.apply(resume) == nil {
		t.Fatal("opened despite damaged backup")
	}
}

func TestPortListenerProof(t *testing.T) {
	who := func(i int, pid uint32) bool { return i == 0 && pid == 1 || i > 0 && pid == 2 }
	var v4 [4 + 24*2]byte
	v4[0] = 2
	v4[4+8+1] = 80
	v4[4+20] = 1
	b := v4[4+24:]
	b[4] = 127
	b[7] = 1
	b[8] = 18045 >> 8
	b[9] = 18045 & 255
	b[20] = 2
	var found [3]bool
	if !matchListeners(v4[:], false, setupPorts, who, &found) || found != [3]bool{true, true, false} {
		t.Fatal("IPv4")
	}
	var v6 [4 + 56]byte
	v6[0] = 1
	b = v6[4:]
	b[10] = 255
	b[11] = 255
	b[12] = 127
	b[15] = 1
	b[20] = 18046 >> 8
	b[21] = 18046 & 255
	b[52] = 2
	if !matchListeners(v6[:], true, setupPorts, who, &found) || !found[2] {
		t.Fatal("mapped IPv4")
	}
	if listenerPortState(v4[:], false, "80") != portBusy ||
		listenerPortState(v4[:], false, "18045") != portBusy ||
		listenerPortState(v6[:], true, "18046") != portBusy ||
		listenerPortState(v4[:], false, "18046") != portFree ||
		listenerPortState(v4[:4], false, "80") != portUnknown ||
		listenerPortState(nil, true, "18046") != portUnknown {
		t.Fatal("wildcard, loopback, mapped IPv4 or invalid listener table")
	}
	v4[24] = 2
	if matchListeners(v4[:], false, setupPorts, who, &found) {
		t.Fatal("wrong PID")
	}
	b[12] = 10
	if matchListeners(v6[:], true, setupPorts, who, &found) || matchListeners(v4[:4], false, setupPorts, who, &found) {
		t.Fatal("wrong binding or truncated")
	}
}

func TestPortStolenAfterStop(t *testing.T) {
	pc, q, l := switchFixture(t)
	old, _ := readPortFiles(q.root)
	l.job.pc = &portFixture{fakeInstaller: pc, test: func(port string, _ bool) string {
		if port == testNext[0] && pc.service(backend).state == stopped {
			return portBusy
		}
		return portFree
	}}
	if _, e := l.ChangePorts(q.root, setupPorts.fields(), testNext.fields(), ""); e == nil {
		t.Fatal("unexpected success")
	}
	now, _ := readPortFiles(q.root)
	s := inspect(pc, q.root)
	if !s.stopped() || s.config.maintenance != "开启" || now != old || len(pc.calls) != 2 || activePortRecord(q.root) {
		t.Fatal("late conflict wrote files or reopened entry")
	}
}
func TestPortUnreviewedRefused(t *testing.T) {
	pc, q, l := switchFixture(t)
	x, _ := readPair(q.root)
	v := evidence{ReviewView: ReviewView{ID: newID(), State: "review", Keys: []string{"logging.level.root"}}, Digest: fingerprint(x)}
	v.Time = recordTime(v.ID)
	if e := v.save(q.root); e != nil {
		t.Fatal(e)
	}
	if _, e := l.ChangePorts(q.root, setupPorts.fields(), testNext.fields(), ""); e == nil || len(pc.calls) != 0 {
		t.Fatal("accepted pending review")
	}
}
