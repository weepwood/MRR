package main

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestEditor(t *testing.T) {
	pc, q := environment(t)
	p := filepath.Join(pc.root, prodFile)
	sec := filepath.Join(pc.root, secretFile)
	data, _ := os.ReadFile(p)
	source := "\ufeff# 注释\r\n" + strings.ReplaceAll(string(data), "\n", "\r\n") + "\r\ncustom.keep=left=right\r\n"
	mustWrite(t, p, source)
	old, _ := os.ReadFile(sec)
	s, e := q.openEditor()
	if e != nil {
		t.Fatal(e)
	}
	if s.visible[dbPass] != "" || s.visible[dbUser] != "dummy" {
		t.Fatal("incorrect editor masking")
	}
	change := values{dbUser: "mrr_app", dbPass: "synthetic=:value#$", poolMax: "25", poolMin: "3", "image.basePath": `D:\images`}
	if e = q.save(s, change); e != nil {
		t.Fatal(e)
	}
	a, b := readProps(p), readProps(sec)
	body, _ := os.ReadFile(p)
	if !strings.HasPrefix(string(body), "\ufeff# 注释\r\n") || !strings.Contains(string(body), "custom.keep=left=right\r\n") || a.values[dbUser] != "mrr_app" || a.values["image.basePath"] != "D:/images" || b.values[dbPass] != change[dbPass] || b.values["JWT_SECRET_KEY"] != "synthetic" {
		t.Fatal("unrelated field changed")
	}
	items, _ := filepath.Glob(filepath.Join(pc.root, "secrets", "config-backup-*"))
	if len(items) != 1 || !exactFile(filepath.Join(items[0], filepath.Base(sec)), string(old)) || !exactFile(filepath.Join(items[0], filepath.Base(p)), source) {
		t.Fatal("missing backups")
	}
	if q.save(s, change) == nil {
		t.Fatal("stale write")
	}
	s, e = q.openEditor()
	if e != nil {
		t.Fatal(e)
	}
	if e = q.save(s, values{dbPass: "", "logging.level.root": "warn"}); e != nil {
		t.Fatal(e)
	}
	if readProps(sec).values[dbPass] != change[dbPass] || readProps(p).values["logging.level.root"] != "WARN" {
		t.Fatal("empty password did not preserve the old credential")
	}
	if len(pc.calls) != 0 || pc.locked {
		t.Fatal("service or lock side effect")
	}
}
func TestRejectEdits(t *testing.T) {
	for _, bad := range []values{
		{"JWT_SECRET_KEY": "bad"}, {"server.port": "9000"}, {dbPass: "abc\nserver.port=9999"}, {dbUser: "${user}"}, {dbPass: "CHANGE_ME"},
		{jdbcKey: "jdbc:postgresql://user:password@host/db"}, {jdbcKey: "jdbc:postgresql://host:99999/db"}, {jdbcKey: "jdbc:postgresql://host/db?user=name"},
		{"image.url": "https://host/img?key=bad"}, {"image.url": "http://x:y@host/"}, {"logging.level.root": "DEBUG"}, {poolMax: "3", poolMin: "5"},
		{"oss.access-key-id": "only-one"}, {"image.basePath": "D:/../unsafe"}, {javaKey: "replace"}, {},
	} {
		if _, e := validateEdits(bad, values{}, false); e == nil {
			t.Fatal("unsafe input accepted")
		}
	}
	pc, q := environment(t)
	pc.denied = true
	if _, e := q.openEditor(); e == nil {
		t.Fatal("no privilege")
	}
	pc.denied = false
	s, _ := q.openEditor()
	pc.locked = true
	if q.save(s, values{dbUser: "demo"}) == nil {
		t.Fatal("ignored mutex")
	}
	pc.locked = false
	for _, bad := range []string{"x=1\nx=2", "broken\\\nwrapped", "spring.datasource.password=wrong", "bad syntax"} {
		mustWrite(t, filepath.Join(pc.root, prodFile), bad)
		if _, e := q.openEditor(); e == nil {
			t.Fatal("unsafe config accepted")
		}
	}
}
func TestRestoreAfterSecondWriteFails(t *testing.T) {
	pc, _ := environment(t)
	pair, e := readPair(pc.root)
	if e != nil {
		t.Fatal(e)
	}
	calls := 0
	e = commitChanges(pc.root, pair, map[string]string{prodFile: "a=b", secretFile: "b=a"}, func(from, to string) error {
		calls++
		if calls == 2 {
			return errors.New("simulated failure")
		}
		return os.Rename(from, to)
	})
	now, err := readPair(pc.root)
	if e == nil || err != nil || calls != 2 || pair != now {
		t.Fatal("partial write not restored")
	}
}
func TestRejectLinkedConfiguration(t *testing.T) {
	pc, q := environment(t)
	if normalTree(filepath.Join(pc.root, "missing")) {
		t.Fatal("missing parent accepted")
	}
	other := filepath.Join(pc.root, "real-config")
	if e := os.Rename(filepath.Join(pc.root, "config"), other); e != nil {
		t.Fatal(e)
	}
	if e := os.Symlink(other, filepath.Join(pc.root, "config")); e != nil {
		t.Skip("symlink privilege unavailable")
	}
	if _, e := q.openEditor(); e == nil {
		t.Fatal("followed linked configuration")
	}
}
