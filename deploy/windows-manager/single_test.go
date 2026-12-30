package main

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestSingleInputs(t *testing.T) {
	v := values{managedDB: "yes", dataVolume: "D", newPort: "5432", jdbcKey: "remote"}
	if freshInputs(v) != nil || v[jdbcKey] != "jdbc:postgresql://127.0.0.1:5432/imgapi?currentSchema=app" || len(v[dbPass]) < 40 {
		t.Fatal("target")
	}
	for _, s := range []string{"A", "Z:", "c", "..", "\\", "D:"} {
		v[dataVolume] = s
		if freshInputs(v) == nil {
			t.Fatal("volume", s)
		}
	}
	v[dataVolume] = "D"
	v[portKeys[0]] = "5432"
	if freshInputs(v) == nil {
		t.Fatal("port conflict")
	}
	for _, s := range []string{"postgres", "Replication", "template1", "db'; DROP ROLE x", "user=postgres"} {
		if safeName(s) {
			t.Fatal("unexpected name")
		}
	}
}
func testLocalAttach(t *testing.T, v *vaultEngine, d string) {
	p := v.tools
	admin := pgTarget{localDB, v.cfg.Spec.Port, "mrr", "fixture_admin", filepath.Join(d, "admin.pass")}
	db := admin
	db.user = localRole
	db.passfile = filepath.Join(d, "secrets", localPass)
	r, e := p.overview(admin)
	if e != nil || !r.Checked || r.Notice != "" {
		t.Fatal("inspect", r, e)
	}
	root := admin
	root.db = "postgres"
	raw, err := os.ReadFile(admin.passfile)
	if err != nil {
		t.Fatal(err)
	}
	if os.WriteFile(admin.passfile, append(raw, []byte(strings.Replace(string(raw), ":mrr:", ":postgres:", 1))...), 0600) != nil {
		t.Fatal("fixture")
	}
	pw := randomText(36)
	if e = p.createAppDB(root, pw); e != nil {
		t.Fatal("fresh", e)
	}
	newAdmin := root
	newAdmin.db = "imgapi"
	f, e := os.OpenFile(admin.passfile, os.O_APPEND|os.O_WRONLY, 0600)
	if e != nil {
		t.Fatal(e)
	}
	_, e = f.WriteString(strings.Replace(string(raw), ":mrr:", ":imgapi:", 1))
	if f.Close() != nil || e != nil {
		t.Fatal("fixture login")
	}
	if e = p.prepareExtensions(newAdmin); e != nil {
		t.Fatal("baseline extensions", e)
	}
	app := admin
	app.db = "imgapi"
	app.user = "mrr_app"
	app.passfile = filepath.Join(d, "app.pass")
	if e = writeNew(app.passfile, passLine(localDB, app, app.user, pw)); e != nil {
		t.Fatal(e)
	}
	if result, e := p.safeSQL(app, "SELECT current_user,has_database_privilege(current_database(),'CREATE'),rolsuper FROM pg_roles WHERE rolname=current_user;"); e != nil || result != "mrr_app|t|f" {
		t.Fatal("new owner", e)
	}
	if e = p.createAppDB(root, pw); e == nil {
		t.Fatal("role overwritten")
	}
	if _, e = p.safeSQL(admin, "DROP DATABASE imgapi; DROP ROLE mrr_app;"); e != nil {
		t.Fatal(e)
	}
	if _, e = p.safeSQL(admin, "CREATE DATABASE other_app;"); e != nil {
		t.Fatal(e)
	}
	if e = p.authorize(db, admin, localDB, "fixture", r); !errors.Is(e, pgRefused) {
		t.Fatal("shared cluster not blocked", e)
	}
	if _, e = p.safeSQL(admin, "DROP DATABASE other_app;"); e != nil {
		t.Fatal(e)
	}
	if e = p.authorize(db, admin, localDB, "fixture", r); e != nil {
		t.Fatal("attach", e)
	}
	if e = p.authorize(db, admin, localDB, "fixture", r); !errors.Is(e, pgConflict) {
		t.Fatal("repeated", e)
	}
	r, e = p.managerProbe(db)
	if e != nil || !r.Ready {
		t.Fatal("recheck", e)
	}
	binding, err := localBindingFor(db)
	if err != nil {
		t.Fatal(err)
	}
	health, err := p.safeSQL(db, healthSQL)
	var h DBHealth
	if err != nil || !healthMatches(health, binding, &h) || h.Max == 0 || h.Sessions == 0 {
		t.Fatal("live diagnostic", err)
	}
	binding.OID = "0"
	if healthMatches(health, binding, &h) {
		t.Fatal("wrong database accepted")
	}
	if _, err := p.safeSQL(db, "SELECT * FROM app.mr_patient;"); err == nil {
		t.Fatal("diagnostic role can read patient data")
	}
	t.Log("verified real PG16 health query, wrong identity rejection, no patient SELECT")
	ops := db
	ops.user = "mrr_ops_read"
	ops.passfile = filepath.Join(d, "secrets", "manager.pgpass")
	if rows, e := p.query(ops, workSQL()); e != nil || strings.Count(rows, "\n") != workCount-1 {
		t.Fatal("read-only", e)
	}
	if _, e := p.query(ops, "SELECT * FROM app.mr_patient"); e == nil {
		t.Fatal("patient data accessible")
	}
	ops.user = "mrr_ops_backup"
	if result, e := p.query(ops, "SELECT v FROM public.proof"); e != nil || result != "base" {
		t.Fatal("data changed", e)
	}
	v.cfg.Instance = d
	v.cfg.System = r.system
}

type singleInstallerFixture struct {
	*fakeInstaller
	ran, finished bool
	password      string
}

func (p *singleInstallerFixture) provision16(t task, v values) (func() error, error) {
	if !p.locked || !noServices(p) || v[dbUser] != "mrr_app" {
		return nil, pgRefused
	}
	p.ran = true
	p.password = v[dbPass]
	return func() error { p.finished = true; return nil }, nil
}
func TestSingleInstallGate(t *testing.T) {
	for _, mode := range []string{"new", "occupied", "unsafe"} {
		i, q, v := installFixture(t, "setup")
		pc := &singleInstallerFixture{fakeInstaller: i}
		q.pc = pc
		v[managedDB] = "yes"
		v[newPort] = "5544"
		v[dataVolume] = "D"
		delete(v, dbPass)
		if mode == "occupied" {
			pc.services[backend] = service{state: running, root: q.root}
		}
		if mode == "unsafe" {
			v[dataVolume] = "../"
		}
		e := q.install(v)
		if mode != "new" {
			if e == nil || pc.ran {
				t.Fatal("unsafe init", mode)
			}
			continue
		}
		if e != nil || !pc.ran || !pc.finished || pc.registered != 2 {
			t.Fatal("first install", e)
		}
		if got := readProps(filepath.Join(q.root, secretFile)).values[dbPass]; got != pc.password || len(got) < 40 {
			t.Fatal("credentials lost")
		}
		if got := readProps(filepath.Join(q.root, prodFile)).values[jdbcKey]; got != "jdbc:postgresql://127.0.0.1:5544/imgapi?currentSchema=app" {
			t.Fatal("wrong instance")
		}
	}
}
