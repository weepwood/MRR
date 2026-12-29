package main

import (
	"bytes"
	"os"
	"path/filepath"
	"testing"
)

func TestOfflineRuntime(t *testing.T) {
	if materializePG([]byte("corrupt"), t.TempDir(), true) == nil {
		t.Fatal("digest bypassed")
	}
	data, e := os.ReadFile("build/pg16.zip")
	if os.IsNotExist(e) {
		t.Skip("prepare the pinned PG16 runtime first")
	}
	if e != nil {
		t.Fatal(e)
	}
	dir := t.TempDir()
	if e = materializePG(data, dir, true); e != nil {
		t.Fatal(e)
	}
	for _, file := range []string{"bin/postgres.exe", "bin/initdb.exe", "bin/pg_ctl.exe", "bin/psql.exe", "bin/pg_restore.exe", "bin/pg_receivewal.exe", "bin/pg_basebackup.exe", "bin/pg_verifybackup.exe", "bin/pg_dump.exe", "bin/libpq.dll", "share/postgresql.conf.sample", "lib/pg_stat_statements.dll", "lib/pg_trgm.dll", "share/extension/pg_stat_statements.control", "share/extension/pg_trgm.control", "server_license.txt", "commandlinetools_3rd_party_licenses.txt"} {
		if b, e := os.ReadFile(filepath.Join(dir, file)); e != nil || len(b) == 0 || filepath.Ext(file) == ".exe" && !bytes.HasPrefix(b, []byte("MZ")) {
			t.Fatal(file)
		}
	}
	if materializePG(data, dir, false) != nil {
		t.Fatal("refresh")
	}
	if os.WriteFile(filepath.Join(dir, "bin", "libpq.dll"), []byte("corrupt"), 0600) != nil || materializePG(data, dir, false) == nil {
		t.Fatal("runtime drift")
	}
}
