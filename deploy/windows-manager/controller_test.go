package main

import (
	"encoding/json"
	"path/filepath"
	"strings"
	"sync"
	"testing"
)

func bridge(q task) *Live {
	return &Live{busy: &sync.Mutex{}, job: q, local: filepath.IsAbs}
}

func TestDesktopControls(t *testing.T) {
	pc, q := installedFixture(t)
	l := bridge(q)
	v, err := l.Status()
	data, _ := json.Marshal(v)
	if err != nil || !v.Running || v.Identity != "一致" || strings.Contains(string(data), "synthetic") || len(v.Settings) != len(settings) {
		t.Fatal("invalid status or credential leak", err)
	}
	pc.denied = true
	v, _ = l.Status()
	if v.Admin || v.Denied["stop"] == "" || v.Denied["save"] == "" {
		t.Fatal("read-only controls enabled")
	}
	if _, err = l.Run("stop", q.root, "", "", nil); err == nil {
		t.Fatal("unprivileged operation")
	}
	if _, err = l.Edit(); err == nil {
		t.Fatal("unprivileged editor")
	}
	pc.denied = false
	l.busy.Lock()
	if _, err = l.Run("stop", q.root, "", "", nil); err != errBusy {
		t.Fatal("concurrent operation")
	}
	l.busy.Unlock()
	for _, pair := range [][2]string{{"stop", "wrong"}, {"unknown", q.root}} {
		if _, err = l.Run(pair[0], pair[1], "", "", nil); err == nil {
			t.Fatal("invalid request accepted")
		}
	}
	pc.refuse = true
	if msg, e := l.Run("stop", q.root, "", "", nil); msg != "cancelled" || e != nil || !inspect(pc, q.root).running() {
		t.Fatal("cancel failed", msg, e)
	}
	pc.refuse = false
	for _, id := range []string{"pause", "resume", "restart", "stop", "start"} {
		if _, e := l.Run(id, q.root, "", "", nil); e != nil {
			t.Fatal(id, e)
		}
	}
	l.job.chosen = testPackage(t, "1.2.18")
	if _, err = l.Run("deploy", q.root, "wrong", "", nil); err == nil {
		t.Fatal("bad digest")
	}
	if _, err = l.Run("deploy", q.root, l.job.chosen.Hash, "", approval(t, q, l.job.chosen.Hash)); err != nil {
		t.Fatal(err)
	}
	if l.job.chosen.Hash != "" || inspect(pc, q.root).current.Version != "1.2.18" {
		t.Fatal("deployment state")
	}
}

func TestDesktopEditor(t *testing.T) {
	_, q := installedFixture(t)
	l := bridge(q)
	form, e := l.Edit()
	if e != nil || form.Token == "" || form.Base[dbPass] != "" {
		t.Fatal("unsafe edit session", e)
	}
	if _, e = l.Run("save", q.root, "", "stale", values{dbPass: "synthetic"}); e == nil {
		t.Fatal("bad token")
	}
	l.job.confirm = func(msg string) bool {
		if strings.Contains(msg, "synthetic") {
			t.Error("secret in confirmation")
		}
		return true
	}
	change := values{dbPass: "synthetic_other", poolMax: "25", poolMin: "3"}
	if _, e = l.Run("save", q.root, "", form.Token, change); e != nil {
		t.Fatal(e)
	}
	if l.token != "" || len(change) != 0 || readProps(filepath.Join(q.root, secretFile)).values[dbPass] != "synthetic_other" {
		t.Fatal("save state")
	}
	if _, e = l.Edit(); e != nil {
		t.Fatal(e)
	}
	if _, e = l.LoadRoot("relative"); e == nil {
		t.Fatal("relative directory accepted")
	}
	if _, e = l.LoadRoot(q.root); e != nil || l.token != "" || l.job.chosen.Hash != "" {
		t.Fatal("stale session", e)
	}
}

func TestDesktopInstall(t *testing.T) {
	pc, q, input := installFixture(t, "setup")
	l := bridge(q)
	l.job.confirm = func(msg string) bool {
		if strings.Contains(msg, "synthetic_") {
			t.Error("credential in confirmation")
		}
		return true
	}
	if _, e := l.Run("install", q.root, q.chosen.Hash, "", input); e != nil || pc.registered != 2 || !pc.scheduled {
		t.Fatal("install failed", e)
	}
	v, e := l.Status()
	if e != nil || v.Fresh || v.Denied["install"] == "" {
		t.Fatal("duplicate install possible", e)
	}
}
