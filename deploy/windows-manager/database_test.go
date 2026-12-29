package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestDisposablePostgres16(t *testing.T) {
	port, driver, java, secret := os.Getenv("MRR_TEST_EPHEMERAL_PORT"), os.Getenv("MRR_TEST_DRIVER"), os.Getenv("MRR_TEST_JAVA"), os.Getenv("MRR_TEST_EPHEMERAL_SECRET")
	if !validPort(port) || driver == "" || java == "" || secret == "" {
		t.Skip("requires disposable loopback PostgreSQL 16 with synthetic fixtures")
	}
	data, e := os.ReadFile(driver)
	if e != nil {
		t.Fatal("driver fixture missing")
	}
	stage := t.TempDir()
	mustWrite(t, filepath.Join(stage, "backend/mrr-backend.jar"), zipOf(t, map[string]string{"BOOT-INF/lib/postgresql-42.7.14.jar": string(data)}))
	for _, c := range []struct{ db, role, password, want string }{
		{"empty_test", "mrr_probe", secret, ""},
		{"prepared_test", "mrr_probe", secret, ""},
		{"nonempty_test", "mrr_probe", secret, "已有数据表"},
		{"denied_test", "mrr_probe", secret, "缺少"},
		{"postgres", "mrr_probe", secret, "专用空库"},
		{"empty_test", "mrr_probe", secret + "incorrect", "只读预检失败"},
	} {
		in := values{jdbcKey: "jdbc:postgresql://127.0.0.1:" + port + "/" + c.db + "?currentSchema=app", dbUser: c.role, dbPass: c.password}
		e = checkDatabase(java, stage, t.TempDir(), in)
		if (e == nil) != (c.want == "") || e != nil && (!strings.Contains(e.Error(), c.want) || strings.Contains(e.Error(), secret)) {
			t.Errorf("unexpected probe result for %s: %v", c.db, e)
		}
	}
}
