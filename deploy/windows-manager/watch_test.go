package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func freshDuty(t *testing.T, now time.Time) watchState {
	t.Helper()
	d, e := readDuty("")
	if e != nil || d.Rules.Minutes != 5 || d.Enabled || d.Rules.Images || d.Rules.Database || d.Rules.Limits {
		t.Fatal("unsafe defaults")
	}
	d.Enabled = true
	d.Heart = now.Format(time.DateTime)
	d.Started = d.Heart
	return d
}
func TestDutyLifecycle(t *testing.T) {
	now := time.Now().Truncate(time.Second)
	d := freshDuty(t, now)
	first, second := "S-1-5-21-100", "S-1-5-21-200"
	node := Probe{ID: "ba01", Name: "node", State: "异常", Note: "private-host"}
	d.observe(node, now)
	d.observe(node, now)
	good := node
	good.State = "通过"
	d.observe(good, now)
	d.observe(node, now)
	d.observe(node, now)
	if len(d.Alarms) > 0 {
		t.Fatal("must be consecutive")
	}
	d.observe(node, now)
	d.observe(node, now)
	if len(d.Alarms) != 1 || d.Alarms[0].Hits != 4 {
		t.Fatal("not merged")
	}
	id := d.Alarms[0].ID
	if d.update("mute", id, first, now) != nil || len(d.waiting(now)) != 0 {
		t.Fatal("maintenance")
	}
	d.observe(Probe{ID: "backend", Name: "core", State: "异常"}, now)
	if len(d.waiting(now)) != 1 || d.update("mute", d.Alarms[0].ID, first, now) == nil {
		t.Fatal("core missed")
	}
	now = now.Add(30 * time.Minute)
	d.clock(now)
	if d.Silenced != "" || !d.expired(now) || len(d.waiting(now)) != 3 {
		t.Fatal("stale or maintenance expiry")
	}
	d.Heart = now.Format(time.DateTime)
	d.clock(now)
	if d.update("test", "", first, now) != nil {
		t.Fatal("test")
	}
	ids := d.waiting(now)
	d.receipt(ids, "guest", true, now)
	if len(d.waiting(now)) != 4 {
		t.Fatal("unexpected receipt")
	}
	d.receipt(ids, first, false, now)
	if len(d.waiting(now)) != 4 || d.alarm(id).Shown == "" || d.Test != "已展示，未确认" {
		t.Fatal("displayed is not acknowledged")
	}
	d.receipt(ids, first, true, now)
	if len(d.waiting(now)) != 0 || d.Test != "管理员已确认" || d.alarm(id).Closed != "" {
		t.Fatal("ack must not resolve")
	}
	if d.update("claim", id, first, now) != nil || d.update("claim", id, second, now) == nil || d.update("resolve", id, first, now) == nil {
		t.Fatal("claim or early resolve")
	}
	d.observe(good, now)
	if d.update("resolve", id, second, now) == nil || d.update("resolve", id, first, now.Add(11*time.Minute)) == nil {
		t.Fatal("owner or freshness")
	}
	if d.update("takeover", id, second, now) != nil || d.Events[0].Previous != first || d.Events[0].Operator != second {
		t.Fatal("transfer evidence")
	}
	d.observe(good, now)
	if d.alarm(id).Verified != "" || d.update("resolve", id, second, now) == nil {
		t.Fatal("background check after transfer")
	}
	d.alarm(id).NeedsCheck = false
	d.observe(good, now)
	d.observe(node, now)
	if d.alarm(id).Ack != "" || d.alarm(id).Verified != "" {
		t.Fatal("reopened alert")
	}
	d.observe(good, now)
	if d.update("resolve", id, second, now) != nil || d.alarm(id).Closed == "" {
		t.Fatal("acceptance")
	}
	d.observe(node, now)
	if len(d.Alarms) != 3 {
		t.Fatal("new incident needs three failures")
	}
	for _, s := range []string{"private-host", first, second, id, "node", "core"} {
		if strings.Contains(d.summary(now).Text, s) {
			t.Fatal("raw data leaked")
		}
	}
}
func TestDutyScopeAndTiming(t *testing.T) {
	now := time.Now().Truncate(time.Second)
	d := freshDuty(t, now)
	if d.expired(now.Add(10*time.Minute)) || !d.expired(now.Add(601*time.Second)) {
		t.Fatal("threshold")
	}
	d.Rules.Images = true
	p := configPair{prod: "image.server-url-ba01=https://demo.invalid/img\nspring.datasource.url=jdbc:postgresql://127.0.0.1:5432/demo\n"}
	d.Grants, _ = watchTargets(p, d.Rules)
	if !d.authorize(p, "ba01") || d.authorize(p, "db") {
		t.Fatal("separate approval")
	}
	d.Rules.Database = true
	d.Grants, _ = watchTargets(p, d.Rules)
	changed := p
	changed.prod = strings.ReplaceAll(p.prod, "demo", "other")
	for _, id := range []string{"db", "ba01"} {
		if !d.authorize(p, id) || d.authorize(changed, id) || d.authorize(p, id) {
			t.Fatal("revocation", id)
		}
	}
}
func TestDutyBridge(t *testing.T) {
	pc, q := installedFixture(t)
	l := bridge(q)
	r := WatchRules{Minutes: 5}
	act := func(op, id string) (DutyView, error) { return l.WatchAction(q.root, op, id, r) }
	v, e := l.Watch(q.root)
	if e != nil || v.Enabled || v.Rules != r {
		t.Fatal(e)
	}
	pc.denied = true
	if _, e = l.Watch(q.root); e == nil {
		t.Fatal("unprivileged")
	}
	pc.denied = false
	if _, e = l.Watch(filepath.Dir(q.root)); e == nil {
		t.Fatal("wrong root")
	}
	r.Minutes = 1
	if _, e = act("rules", ""); e == nil {
		t.Fatal("unsupported interval")
	}
	r.Minutes = 5
	l.job.confirm = func(string) bool { return false }
	if _, e = act("rules", ""); e == nil {
		t.Fatal("cancellation")
	}
	l.job.confirm = func(string) bool { return true }
	if _, e = act("rules", ""); e != nil {
		t.Fatal(e)
	}
	v, e = act("scan", "")
	if e != nil || v.Last == "" || v.Heart != "" || len(v.Probes) < 10 {
		t.Fatal("manual scan", e)
	}
	for _, p := range v.Probes {
		if (p.ID == "db" || strings.HasPrefix(p.ID, "ba0")) && p.State != "未授权" {
			t.Fatal("implicit grant")
		}
		if p.Group == "容量保障" && p.State != "未设规则" {
			t.Fatal("implicit rule")
		}
	}
	r.Limits = true
	if _, e = act("rules", ""); e != nil {
		t.Fatal(e)
	}
	v, e = act("scan", "")
	if e != nil || len(v.Alarms) < 2 {
		t.Fatal("missing protection evidence", e)
	}
	dir, _ := dutyDir(q.root, false)
	d, e := readDuty(dir)
	if e != nil || d.Enabled || len(d.Events) == 0 {
		t.Fatal("persistence")
	}
	a := &d.Alarms[0]
	a.Owner = "S-1-5-21-100"
	id := a.ID
	if e = d.save(dir); e != nil {
		t.Fatal(e)
	}
	if _, e = act("takeover", id+"|S-1-5-21-300"); e == nil {
		t.Fatal("wrong prior owner")
	}
	v, e = act("takeover", id+"|S-1-5-21-100")
	if e != nil || !v.Alarms[0].NeedsCheck || v.Events[0].Previous == "" {
		t.Fatal("takeover", e)
	}
	if _, e = act("resolve", id); e == nil {
		t.Fatal("early acceptance")
	}
	if _, e = act("scan", ""); e != nil {
		t.Fatal(e)
	}
	d, _ = readDuty(dir)
	if d.alarm(id).NeedsCheck {
		t.Fatal("manual recheck not recorded")
	}
	if e = os.WriteFile(filepath.Join(dir, dutyFile), []byte("{"), 0600); e != nil {
		t.Fatal(e)
	}
	if _, e = act("scan", ""); e == nil {
		t.Fatal("corrupt state replaced")
	}
}

func TestDutyTaskOwnership(t *testing.T) {
	path := "C:/Program Files/院内 & 测试/MRR-Manager.exe"
	for _, mode := range []string{"--watch-collect", "--watch-remind"} {
		body := dutyXML(path, mode)
		if !ownsXML(body, path, mode) || ownsXML(body, path+"-other", mode) || ownsXML(body, path, "--other") || ownsXML(body[:len(body)/2], path, mode) {
			t.Fatal("task ownership")
		}
	}
}
func TestDutyRevokedOnSave(t *testing.T) {
	_, q := installedFixture(t)
	before, e := readPair(q.root)
	if e != nil {
		t.Fatal(e)
	}
	dir, e := dutyDir(q.root, true)
	if e != nil {
		t.Fatal(e)
	}
	d := freshDuty(t, time.Now())
	d.Rules.Database = true
	d.Grants, _ = watchTargets(before, d.Rules)
	if d.Grants["db"] == "" || d.save(dir) != nil {
		t.Fatal("grant setup")
	}
	after := before
	after.prod = strings.Replace(before.prod, ":5432/demo", ":5432/changed", 1)
	release, e := suspendWatchTargets(q.root, before, after)
	if e != nil {
		t.Fatal(e)
	}
	release()
	state, e := readDuty(dir)
	if e != nil || state.authorize(before, "db") || state.authorize(after, "db") {
		t.Fatal("retained old grant")
	}
}
