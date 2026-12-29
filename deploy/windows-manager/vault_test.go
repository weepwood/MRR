package main

import (
	"context"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestVaultPolicy(t *testing.T) {
	r := VaultSpec{Host: "10.40.1.3", Port: "5432", Database: "mrr", Drive: "D", Clock: "02:00", Weekday: 7, Keep: 2}
	if !r.valid() {
		t.Fatal("valid weekly policy refused")
	}
	for _, k := range []string{"public", "badDay", "command", "path", "single", "port", "local", "daily"} {
		x := r
		switch k {
		case "public":
			x.Host = "8.8.8.8"
		case "local":
			x.Host = "127.0.0.1"
		case "port":
			x.Port = "0"
		case "badDay":
			x.Weekday = 8
		case "daily":
			x.Weekday = 0
		case "single":
			x.Keep = 1
		case "command":
			x.Database = "user=postgres"
		case "path":
			x.Drive = "Z:\\.."
		}
		if x.valid() {
			t.Fatal(k)
		}
	}
	now := time.Date(2026, 12, 27, 2, 30, 0, 0, time.Local)
	if !r.due(now, "") || r.due(now, "2026-12-27") || r.due(now.Add(time.Hour*3), "") || r.due(now.Add(time.Hour*24), "") {
		t.Fatal("window")
	}
	if !connectedWAL(12, 15, []uint64{11, 12, 13, 14}) || connectedWAL(12, 15, []uint64{12, 14}) || connectedWAL(12, 15, []uint64{12, 13}) {
		t.Fatal("gap detector")
	}
}

// Only the disposable TLS loopback fixture sets these variables. The production
// Wails binding rejects loopback addresses and never accepts arbitrary paths.
func TestVaultPostgreSQL16(t *testing.T) {
	d := os.Getenv("MRR_VAULT_FIXTURE")
	if d == "" {
		t.Skip("disposable TLS cluster required")
	}
	if !strings.HasPrefix(d, os.Getenv("MRR_WORK")+string(os.PathSeparator)+"vault-pg-") || !validPort(os.Getenv("MRR_VAULT_PORT")) {
		t.Fatal("unexpected fixture")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 85*time.Second)
	defer cancel()
	v := vaultEngine{cfg: vaultConfig{Spec: VaultSpec{Host: "127.0.0.1", Port: os.Getenv("MRR_VAULT_PORT"), Database: "mrr", Drive: "D", Clock: "02:00", Weekday: 7, Keep: 2}, ID: newID(), Enabled: true}, root: filepath.Join(d, "backup"), tools: pgTools{bin: os.Getenv("MRR_VAULT_BIN")}, free: func() uint64 { return 20 << 30 }}
	if os.Getenv("MRR_TEST_SINGLE") == "1" {
		testLocalAttach(t, &v, d)
	}
	if e := v.prepare(); e != nil {
		t.Fatal(e)
	}
	if _, e := v.inspect(ctx, true); e != nil {
		t.Fatal(e)
	}
	if e := v.initChain(); e != nil {
		t.Fatal(e)
	}
	bad := v
	bad.cfg.System = "123"
	if _, e := bad.inspect(ctx, false); e == nil {
		t.Fatal("cluster change accepted")
	}
	bad = v
	bad.cfg.CA = strings.Repeat("0", 64)
	if _, e := bad.inspect(ctx, false); e == nil {
		t.Fatal("CA change accepted")
	}
	done, err := v.receive(ctx)
	if err != nil {
		t.Fatal(err)
	}
	wait := func(ok func() bool) {
		t.Helper()
		for !ok() {
			select {
			case <-done:
				t.Fatal("receiver exited")
			case <-ctx.Done():
				t.Fatal("timeout")
			case <-time.After(250 * time.Millisecond):
			}
		}
	}
	wait(func() bool { p, e := v.inspect(ctx, false); return e == nil && p.Stream })
	var first string
	for i := 0; i < 3; i++ {
		if i > 0 {
			time.Sleep(1100 * time.Millisecond)
		}
		b, e := v.full(ctx, true)
		if e != nil {
			t.Fatal("full", i, e)
		}
		if i == 0 {
			first = b.ID
		}
		if e = v.verifyBase(b); e != nil {
			t.Fatal("verify", e)
		}
		if i == 1 {
			if _, e = os.Stat(v.basePath(first)); e != nil {
				t.Fatal("premature cleanup")
			}
		}
		if i == 2 {
			wait(func() bool { p, e := v.inspect(ctx, false); return e == nil && v.continuous(b, p) })
			rows, err := v.bases()
			if err != nil || len(rows) != 3 {
				t.Fatal("three verified sets required")
			}
			// A missing segment after the oldest retained set must block
			// rotation even though the brand-new set alone has no gap.
			if e := writeNew(filepath.Join(d, "advance"), "ok"); e != nil {
				t.Fatal(e)
			}
			wait(func() bool {
				p, e := v.probe(ctx, false, false)
				return e == nil && p.Current > b.Last+1 && v.continuous(rows[1], p)
			})
			files, err := v.walFiles()
			gap := files[b.Last+1]
			if err != nil || gap == "" || os.Rename(gap, gap+".hold") != nil {
				t.Fatal("gap setup")
			}
			if n, err := v.prune(ctx, b); err == nil || n != 0 {
				t.Fatal("gap did not block retirement")
			}
			if _, e := os.Stat(v.basePath(first)); e != nil {
				t.Fatal("old backup lost after gap")
			}
			if os.Rename(gap+".hold", gap) != nil {
				t.Fatal("segment restoration")
			}
			if _, e = v.prune(ctx, b); e != nil {
				t.Fatal("retention", e)
			}
			if _, e = os.Stat(v.basePath(first)); !os.IsNotExist(e) {
				t.Fatal("expired base still active")
			}
			if e := writeNew(filepath.Join(d, "ready"), v.basePath(b.ID)); e != nil {
				t.Fatal(e)
			}
			wait(func() bool { _, e = os.Stat(filepath.Join(d, "committed")); return e == nil })
			wait(func() bool {
				p, e := v.inspect(ctx, false)
				files, err := v.walFiles()
				return e == nil && err == nil && v.continuous(b, p) && files[b.Last+2] != ""
			})
			p, e := v.probe(ctx, false, false)
			var s VaultStatus
			if e != nil || v.snapshot(&s, p, make(map[uint64]segmentStamp)) != nil || len(s.Copies) != 2 || !s.Covered || !s.Stream {
				t.Fatal("heartbeat", s, e)
			}
			home := filepath.Join(d, "state")
			if newPrivateDir(home) != nil || saveVault(home, "vault.json", v.cfg) != nil || !v.authorized(home) {
				t.Fatal("missing grant")
			}
			s.ID = v.cfg.ID
			s.Beat = time.Now().Add(-time.Hour).Format(time.DateTime)
			if saveVault(home, "heartbeat.json", s) != nil {
				t.Fatal("heartbeat write")
			}
			stale, e := v.status(home, true)
			if e != nil || stale.Warning == "" || stale.Stream || stale.Covered {
				t.Fatal("stale evidence accepted")
			}
			revoke := v.cfg
			revoke.Enabled = false
			if saveVault(home, "vault.json", revoke) != nil || v.authorized(home) {
				t.Fatal("revoke ignored")
			}
			if e := writeNew(filepath.Join(d, "received"), v.walDir()); e != nil {
				t.Fatal(e)
			}
		}
	}
}
