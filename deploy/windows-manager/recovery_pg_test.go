package main

import (
	"context"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"testing"
	"time"
)

func TestRecoveryFixture(t *testing.T) {
	d := os.Getenv("MRR_RECOVERY_FIXTURE")
	if d == "" {
		t.Skip("disposable PG16 only")
	}
	if !strings.HasPrefix(d, os.Getenv("MRR_WORK")+string(os.PathSeparator)+"pitr15-") {
		t.Fatal("unexpected fixture")
	}
	raw, e := os.ReadFile(filepath.Join(d, "synthetic-only"))
	if e != nil {
		t.Fatal(e)
	}
	info := strings.Fields(string(raw))
	if len(info) != 3 {
		t.Fatal("synthetic marker")
	}
	at, _ := strconv.ParseInt(info[2], 10, 64)
	bnd := localBinding{System: info[0], Database: "mrr", Port: "56472", OID: info[1]}
	cfg := vaultConfig{System: bnd.System, Instance: d, Spec: VaultSpec{Database: bnd.Database, Port: bnd.Port, Host: localDB, Drive: "D", Clock: "02:00", Weekday: 7}, Timeline: 1, Segment: 1 << 20, ID: newID(), Enabled: true}
	v := vaultEngine{cfg: cfg, root: d, tools: pgTools{os.Getenv("MRR_RECOVERY_BIN")}, free: func() uint64 { return 1 << 39 }}
	id := newID()
	if os.Mkdir(v.chain(), 0700) != nil || os.Rename(filepath.Join(d, "base"), v.basePath(id)) != nil || os.Rename(filepath.Join(d, "receive"), v.walDir()) != nil {
		t.Fatal("fixture paths")
	}
	b, e := v.checkTar(context.Background(), v.basePath(id), id)
	if e != nil {
		t.Fatal("base", e)
	}
	if saveVault(v.basePath(id), "verified.json", b) != nil {
		t.Fatal("receipt")
	}
	files, e := v.walFiles()
	if e != nil {
		t.Fatal(e)
	}
	window, e := v.window(b, files)
	if e != nil {
		t.Fatal("window", e, window, len(files), b.Last)
	}
	t.Log("verified legacy interval", window.From, window.Until, at)
	target := time.Unix(at, 0)
	current := b
	current.CompletedUTC = time.Unix(window.From-1, 0).UTC().Format(time.RFC3339Nano)
	w, e := v.window(current, files)
	if e != nil || w.Legacy || w.From != window.From || w.Until != window.Until {
		t.Fatal("new receipt time", w, e)
	}
	if _, e = v.plan(current, time.Unix(w.From-1, 0), "test", "E", 1<<39); e == nil {
		t.Fatal("before verified base")
	}

	if _, e = v.plan(b, target, "test", "E", 1); e != errSpace {
		t.Fatal("disk", e)
	}
	if _, e = v.plan(b, time.Unix(window.Until+1, 0), "test", "E", 1<<39); e == nil {
		t.Fatal("overrun")
	}
	p, e := v.plan(b, target, "test", "E", 1<<39)
	if e != nil {
		t.Fatal(e)
	}
	r := RecoveryResult{}
	dir := filepath.Join(d, "trial")
	if e = v.replay(p, bnd, dir, &r, func(s string) error {
		t.Log(s)
		if s == "已核实回放暂停，准备停止临时库" {
			db := v.target()
			db.port = r.Port
			db.passfile = filepath.Join(d, "trial.pgpass")
			ids, err := v.tools.safeSQL(db, "BEGIN READ ONLY; SELECT string_agg(id::text,',' ORDER BY id) FROM public.sandbox;COMMIT;")
			if err != nil || ids != "1,2" {
				t.Errorf("replay mismatch %s %v", ids, err)
				return errTrial
			}
			t.Log("IDs restored before delete", ids)
		}
		return nil
	}); e != nil {
		if log, err := os.ReadFile(filepath.Join(dir, "startup.log")); err == nil {
			t.Log(string(log))
		}
		t.Fatal(e)
	}
	if !r.Verified || !r.Stopped || r.Last == "" {
		t.Fatal(r)
	}
	t.Log("verified read-only pause and shutdown", r.Last)
	if e = checkStoppedCopy(filepath.Join(dir, "data"), bnd.System); e != nil {
		t.Fatal("actual stopped copy", e)
	}
	if checkStoppedCopy(filepath.Join(dir, "data"), "0") == nil {
		t.Fatal("wrong cluster accepted")
	}
	bnd.OID = "0"
	other := RecoveryResult{}
	if err := v.replay(p, bnd, filepath.Join(d, "wrong-identity"), &other, func(s string) error { return nil }); err == nil || other.Verified || !other.Stopped {
		t.Fatal("identity mismatch not stopped", other, err)
	}
	if !absentLocal(filepath.Join(d, "trial.pgpass")) {
		t.Fatal("temporary credential remained")
	}
	t.Log("refused wrong database identity and stopped isolated process")
}
