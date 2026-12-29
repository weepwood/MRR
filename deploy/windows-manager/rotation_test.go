package main

import (
	"crypto/sha256"
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
	"unicode/utf16"
)

func TestWeeklyTriggerAndUpgrade(t *testing.T) {
	now := time.Date(2026, 12, 27, 2, 0, 0, 0, time.Local)
	legacy := planState{Mode: dailyMode}
	if json.Unmarshal([]byte(`{"enabled":true,"clock":"02:00","started":"2026-12-01 02:00:00"}`), &legacy) != nil || legacy.Keep != 0 || legacy.Weekday != 0 || !legacy.rule().next(now).Equal(now.AddDate(0, 0, 1)) {
		t.Fatal("legacy defaults")
	}
	for i := 1; i <= 7; i++ {
		r, e := parseBackupRule(fmt.Sprintf(`{"clock":"02:00","weekday":%d,"keep":4}`, i))
		if e != nil || r.next(now).Weekday() != time.Weekday(i%7) || r.next(now).Sub(now) != time.Duration(i)*24*time.Hour || !r.previous(now).Equal(r.next(now).AddDate(0, 0, -7)) {
			t.Fatal("weekly boundary", i, e)
		}
		file := `C:\Program Files\MRR-Manager-DailyBackup\MRR-Manager.exe`
		raw := scheduledXML(file, dailyMode, r.next(now), true, "", "PT4H", i)
		codes := make([]uint16, 0, len(raw)/2)
		for n := 2; n < len(raw); n += 2 {
			codes = append(codes, uint16(raw[n])|uint16(raw[n+1])<<8)
		}
		xml := string(utf16.Decode(codes))
		if !ownedAndEnabled(raw, file, dailyMode) || !strings.Contains(xml, "<WeeksInterval>1</WeeksInterval><DaysOfWeek><"+time.Weekday(i%7).String()+"/></DaysOfWeek>") || strings.Contains(xml, "ScheduleByDay") {
			t.Fatal(xml)
		}
	}
	for _, input := range []string{`{}`, `{"clock":"02:00","weekday":8,"keep":2}`, `{"clock":"02:00","weekday":-1,"keep":0}`, `{"clock":"24:00","weekday":0,"keep":3}`, `{"clock":"02:00","weekday":7,"keep":53}`, `{"clock":"02:00","weekday":7,"keep":-1}`, `{"clock":"02:00","weekday":7,"keep":2,"keep":1}`} {
		if _, e := parseBackupRule(input); e == nil {
			t.Fatal("accepted", input)
		}
	}
	if (WatchRules{}).backupHours() != 24 || (WatchRules{Weekly: true}).backupHours() != 170 {
		t.Fatal("alert policy")
	}
	p := legacy
	p.Weekday = 7
	p.Keep = 4
	runs := 0
	tick := func(at time.Time) error {
		return p.daily(at, func() error { return nil }, func() error { runs++; return nil })
	}
	if tick(now.AddDate(0, 0, -1)) != nil || runs != 0 || tick(now) != nil || tick(now.Add(time.Hour)) != nil || runs != 1 {
		t.Fatal("wrong day or duplicate")
	}
	if v := p.view(now.AddDate(0, 0, 5), true); v.Warning != "" || v.Next != "2027-01-03 02:00:00" {
		t.Fatal("unexpected missed backup", v)
	}
	if v := p.view(now.AddDate(0, 0, 7).Add(time.Hour), true); v.Warning == "" {
		t.Fatal("no missed-week alert")
	}
	if tick(now.AddDate(0, 0, 7).Add(3*time.Hour)) == nil || runs != 1 {
		t.Fatal("late job executed")
	}
	if tick(now.AddDate(0, 0, 14)) != nil || runs != 2 {
		t.Fatal("next week")
	}
}
func rotationFixture(t *testing.T) (planState, string, func(int) Archive) {
	t.Helper()
	root := t.TempDir()
	if newPrivateDir(filepath.Join(root, "secrets")) != nil {
		t.Fatal("private directory")
	}
	dir, e := archiveDir(root, true)
	if e != nil {
		t.Fatal(e)
	}
	p := planState{Mode: dailyMode, Root: root, Grant: strings.Repeat("a", 64), PlanView: PlanView{Enabled: true, Clock: "02:00", Weekday: 7, Keep: 2}}
	makeArchive := func(i int) Archive {
		id := fmt.Sprintf("202601%02dT020000Z-ABCDEFGH", i)
		data := fmt.Sprintf("Synthetic dump %02d", i)
		a := Archive{ID: id, Time: recordTime(id), Hash: fmt.Sprintf("%x", sha256.Sum256([]byte(data))), Size: int64(len(data)), OriginalSize: 4096, Checked: recordTime(id), Rolling: true, Automatic: true}
		a.Origin = p.origin(a)
		if writeNew(a.file(dir), data) != nil || a.store(dir) != nil {
			t.Fatal("test archive")
		}
		return a
	}
	return p, dir, makeArchive
}
func TestRotationScope(t *testing.T) {
	p, dir, makeArchive := rotationFixture(t)
	var other []Archive
	for i := 1; i <= 5; i++ {
		a := makeArchive(i)
		switch i {
		case 1:
			a.Automatic = false
			a.Rolling = false
			a.Origin = ""
		case 2:
			a.External = true
		case 3:
			a.Rolling = false
			a.Origin = p.origin(a)
		case 4:
			q := p
			q.Grant = strings.Repeat("b", 64)
			a.Origin = q.origin(a)
		case 5:
			a.Origin = ""
		}
		if a.store(dir) != nil {
			t.Fatal("metadata")
		}
		other = append(other, a)
	}
	first, second, third, last := makeArchive(6), makeArchive(7), makeArchive(8), makeArchive(9)
	if e := writeNew(first.file(dir)+".partial", "partial"); e != nil {
		t.Fatal(e)
	}
	p.Keep = 0
	if n, e := p.rotate(dir, last); e != nil || n != 0 {
		t.Fatal("unapproved cleanup")
	}
	p.Keep = 2
	if n, e := p.rotate(dir, last); e != nil || n != 2 {
		t.Fatal(n, e)
	}
	for _, a := range append(other, third, last) {
		if _, e := archiveInfo(a.file(dir)); e != nil {
			t.Fatal("unrelated or retained copy lost", a.ID)
		}
	}
	if _, e := os.Stat(first.file(dir) + ".partial"); e != nil {
		t.Fatal("partial lost")
	}
	for _, a := range []Archive{first, second} {
		if _, e := os.Lstat(a.file(dir)); !os.IsNotExist(e) {
			t.Fatal("old dump still present")
		}
		if _, e := os.Stat(retiredPath(dir, a.ID)); e != nil {
			t.Fatal("retirement receipt missing")
		}
	}
	if n, e := p.rotate(dir, last); e != nil || n != 0 {
		t.Fatal("not idempotent")
	}
	proof := backupProof(p.Root, time.Now().AddDate(2, 0, 0))
	if proof.Unverified != 0 || proof.Generated != last.Time {
		t.Fatal("retired metadata counted as missing", proof)
	}
}

func TestRotationRefusesUncertainFiles(t *testing.T) {
	for _, fault := range []string{"old", "kept", "new", "missing", "corrupt", "link", "drill", "revoke", "clock", "receipt", "wrongdir"} {
		t.Run(fault, func(t *testing.T) {
			p, dir, makeArchive := rotationFixture(t)
			oldest, kept, fresh := makeArchive(1), makeArchive(2), makeArchive(3)
			d := dir
			switch fault {
			case "old", "kept", "new":
				a := map[string]Archive{"old": oldest, "kept": kept, "new": fresh}[fault]
				mustWrite(t, a.file(dir), strings.Repeat("x", int(a.Size)))
			case "missing":
				if os.Remove(fresh.file(dir)) != nil {
					t.Fatal("setup")
				}
			case "corrupt":
				mustWrite(t, recordPath(dir, fresh.ID), "{")
			case "link":
				if os.Link(oldest.file(dir), oldest.file(dir)+".link") != nil {
					t.Fatal("setup")
				}
			case "drill":
				oldest.DrillState = "failed"
				if oldest.store(dir) != nil {
					t.Fatal("setup")
				}
			case "revoke":
				p.Revoked = true
			case "clock":
				fresh = kept
			case "receipt":
				mustWrite(t, retiredPath(dir, oldest.ID), "pending")
			case "wrongdir":
				d = t.TempDir()
			}
			if n, e := p.rotate(d, fresh); e == nil || n != 0 {
				t.Fatal("unsafe rotation", fault, n)
			}
			if _, e := os.Stat(oldest.file(dir)); e != nil {
				t.Fatal("oldest lost")
			}
		})
	}
}
