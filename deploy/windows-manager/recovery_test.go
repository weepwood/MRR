package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func approval(t *testing.T, q task, expected string) values {
	t.Helper()
	old, e := installed(q.root)
	if e != nil {
		t.Fatal(e)
	}
	return values{"version": old.Version, "commit": old.Commit, "expected": expected, "window": "yes", "backup": "yes", "migration": "yes"}
}

func TestBackupRestoreAndPending(t *testing.T) {
	for _, include := range []bool{false, true} {
		pc, q := installedFixture(t)
		l := bridge(q)
		form, _ := l.Edit()
		if _, e := l.Run("save", q.root, "", form.Token, values{dbUser: "edited", dbPass: "private-new"}); e != nil {
			t.Fatal(e)
		}
		list, e := l.Backups(q.root)
		if e != nil || len(list) != 1 || !list[0].Valid {
			t.Fatal(e, list)
		}
		l = bridge(q)
		l.job.chosen = testPackage(t, "1.2.18")
		status, _ := l.Status()
		if status.Pending == "" || status.Denied["deploy"] == "" {
			t.Fatal("lost pending restart")
		}
		r, e := l.PreviewRestore(q.root, list[0].ID, include)
		if e != nil || r.Token == "" || len(r.Rows) != map[bool]int{true: 2, false: 1}[include] {
			t.Fatal(e, r.Rows)
		}
		body, _ := json.Marshal(r)
		if strings.Contains(string(body), "synthetic") || strings.Contains(string(body), "private-new") {
			t.Fatal("credential in view")
		}
		count := 0
		l.job.confirm = func(msg string) bool { count++; return true }
		calls := len(pc.calls)
		if _, e := l.Restore(q.root, r.Token); e != nil {
			t.Fatal(e)
		}
		if _, e := l.Restore(q.root, r.Token); e == nil {
			t.Fatal("replay")
		}
		if count != len(r.Rows) || len(pc.calls) != calls {
			t.Fatal("wrong confirmations or service action")
		}
		p, _ := readPair(q.root)
		secrets := parseProps(p.secret).values
		if secrets["JWT_SECRET_KEY"] != "synthetic" || secrets[dbPass] != map[bool]string{true: "synthetic", false: "private-new"}[include] || parseProps(p.prod).values[dbUser] != "dummy" {
			t.Fatal("restore scope")
		}
		backups, e := l.Backups(q.root)
		if e != nil || len(backups) != 2 {
			t.Fatal("undo backup missing", e)
		}
		if _, e = l.Run("restart", q.root, "", "", nil); e != nil {
			t.Fatal(e)
		}
		if pendingState(q.root) != "" {
			t.Fatal("restart marker not cleared")
		}
	}
}
func TestBackupSafety(t *testing.T) {
	for _, mode := range []string{"cancel", "changed", "tamper", "link", "invalid", "locked", "legacy", "denied"} {
		t.Run(mode, func(t *testing.T) {
			pc, q := installedFixture(t)
			l := bridge(q)
			if _, e := l.BackupNow(q.root); e != nil || pendingState(q.root) != "" {
				t.Fatal(e)
			}
			list, _ := l.Backups(q.root)
			id := list[0].ID
			if _, e := l.PreviewRestore(q.root, "../../other", false); e == nil {
				t.Fatal("traversal")
			}
			form, _ := l.Edit()
			if _, e := l.Run("save", q.root, "", form.Token, values{dbUser: "edited"}); e != nil {
				t.Fatal(e)
			}
			dir := filepath.Join(q.root, "secrets", backupPrefix+id)
			file := filepath.Join(dir, filepath.Base(secretFile))
			r, e := l.PreviewRestore(q.root, id, false)
			if e != nil {
				t.Fatal(e)
			}
			switch mode {
			case "cancel":
				pc.refuse = true
			case "changed":
				mustWrite(t, filepath.Join(q.root, prodFile), "x=y")
			case "tamper":
				mustWrite(t, file, "a=b")
			case "legacy":
				if os.Remove(filepath.Join(dir, "manager.json")) != nil {
					t.Fatal("fixture")
				}
				if _, b := verifyBackup(q.root, id); b.State != "无校验记录" {
					t.Fatal("old backup")
				}
			case "invalid":
				r.Token = "other"
			case "link":
				if os.Remove(file) != nil || os.Symlink(filepath.Join(q.root, secretFile), file) != nil {
					t.Skip("no symlinks")
				}
			case "locked":
				pc.locked = true
			case "denied":
				pc.denied = true
			}
			before, _ := readPair(q.root)
			msg, e := l.Restore(q.root, r.Token)
			after, _ := readPair(q.root)
			if e == nil && msg != "cancelled" || before != after {
				t.Fatal("unsafe restore")
			}
		})
	}
}
func TestManagedUpgrade(t *testing.T) {
	for _, mode := range []string{"good", "manual", "missing", "mismatch", "cancel", "stale", "drain", "changed", "failed", "skip", "corrupt", "pending"} {
		t.Run(mode, func(t *testing.T) {
			pc, q := installedFixture(t)
			q.chosen = testPackage(t, "1.2.18")
			l := bridge(q)
			in := approval(t, q, strings.ToUpper(q.chosen.Hash))
			n := 0
			l.job.log = func(s string) {
				if mode == "failed" && strings.Contains(s, "启动唯一") {
					pc.unhealthy = true
				}
			}
			l.job.confirm = func(s string) bool {
				n++
				if mode == "changed" {
					mustWrite(t, filepath.Join(q.root, prodFile), "x=y")
				}

				return !(mode == "cancel" && n == 2 || mode == "drain" && n == 2)
			}
			switch mode {
			case "mismatch":
				in["expected"] = strings.Repeat("0", 64)
				in["manual"] = "yes"
			case "manual", "cancel":
				in["expected"] = ""
				in["manual"] = "yes"
			case "missing":
				delete(in, "expected")
			case "stale":
				in["commit"] = "old"
			case "skip":
				delete(in, "backup")
			case "corrupt":
				mustWrite(t, q.chosen.Path, "oops")
			case "pending":
				s, _ := q.openEditor()
				if e := q.save(s, values{dbUser: "other"}); e != nil {
					t.Fatal(e)
				}
			}
			msg, e := l.Run("deploy", q.root, q.chosen.Hash, "", in)
			rows, err := bridge(q).Upgrades(q.root)
			if err != nil {
				t.Fatal(err)
			}
			if mode == "good" || mode == "manual" {
				if e != nil || len(rows) != 1 || rows[0].Result != "ok" || rows[0].Step != 7 || rows[0].Manual != (mode == "manual") || n != map[bool]int{true: 3, false: 2}[mode == "manual"] {
					t.Fatal(e, rows, n)
				}
				if inspect(pc, q.root).entry != "维护响应 503" {
					t.Fatal("opened automatically")
				}
				if _, err = l.Run("resume", q.root, "", "", nil); err != nil {
					t.Fatal(err)
				}
			} else {
				if e == nil && msg != "cancelled" {
					t.Fatal("missing block")
				}
				if mode == "failed" || mode == "drain" {
					if inspect(pc, q.root).entry != "维护响应 503" || len(rows) != 1 || rows[0].Step != map[bool]int{true: 6, false: 4}[mode == "failed"] {
						t.Fatal("lost maintenance or journal", e, rows)
					}
				} else if readConfig(q.root).maintenance != "关闭" {
					t.Fatal("changed maintenance during preflight")
				}
			}
		})
	}
}

func TestRestartFailurePreservesPending(t *testing.T) {
	pc, q := installedFixture(t)
	s, _ := q.openEditor()
	if e := q.save(s, values{dbUser: "edited"}); e != nil {
		t.Fatal(e)
	}
	q.log = func(line string) {
		if strings.Contains(line, "启动唯一") {
			pc.unhealthy = true
		}
	}
	if q.apply(restart) == nil || pendingState(q.root) == "" {
		t.Fatal("pending lost after unhealthy restart")
	}
	if readConfig(q.root).maintenance != "开启" {
		t.Fatal("maintenance lost")
	}
}

func TestJournalAfterInterruption(t *testing.T) {
	_, q := installedFixture(t)
	q.chosen = testPackage(t, "1.2.18")
	j, e := q.reviewUpgrade(approval(t, q, q.chosen.Hash))
	if e != nil {
		t.Fatal(e)
	}
	q.upgrade = j
	if e = q.phase(5); e != nil {
		t.Fatal(e)
	}
	rows, e := bridge(q).Upgrades(q.root)
	if e != nil || len(rows) != 1 || rows[0].Step != 5 || rows[0].Result != "running" {
		t.Fatal("interrupted release", e)
	}
	file := filepath.Join(j.dir, releasePrefix+j.ID+".json")
	body, e := os.ReadFile(file)
	if e != nil || strings.Contains(string(body), "synthetic") || strings.Contains(string(body), "dummy") {
		t.Fatal("unsafe journal")
	}
	mustWrite(t, file, "invalid")
	rows, e = bridge(q).Upgrades(q.root)
	if e != nil || len(rows) != 1 || rows[0].Result != "invalid" {
		t.Fatal("bad journal")
	}
}

func TestRecoveryAfterConfirmConflict(t *testing.T) {
	_, q := installedFixture(t)
	l := bridge(q)
	s, _ := q.openEditor()
	if e := q.save(s, values{dbUser: "edited"}); e != nil {
		t.Fatal(e)
	}
	items, _ := l.Backups(q.root)
	v, e := l.PreviewRestore(q.root, items[0].ID, false)
	if e != nil {
		t.Fatal(e)
	}
	l.job.confirm = func(string) bool {
		mustWrite(t, filepath.Join(q.root, "secrets", backupPrefix+items[0].ID, filepath.Base(prodFile)), "x=y")
		return true
	}
	if _, e := l.Restore(q.root, v.Token); e == nil {
		t.Fatal("backup swapped during confirm")
	}
	p, _ := readPair(q.root)
	if parseProps(p.prod).values[dbUser] != "edited" {
		t.Fatal("overwrote user")
	}
}

func TestUpgradeStoppedAndSupervised(t *testing.T) {
	pc, q := installedFixture(t)
	if e := q.apply(stop); e != nil {
		t.Fatal(e)
	}
	q.chosen = testPackage(t, "1.2.18")
	if _, e := bridge(q).Run("deploy", q.root, q.chosen.Hash, "", approval(t, q, q.chosen.Hash)); e != nil {
		t.Fatal(e)
	}
	s := inspect(pc, q.root)
	if !s.running() || s.entry != "维护响应 503" || s.current.Version != "1.2.18" {
		t.Fatal("wrong final state")
	}
}
