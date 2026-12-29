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

type localDBFixture struct {
	*fakeInstaller
	java string
}

func (p *localDBFixture) database(_ string, stage, tmp string, v values) error {
	return checkDatabase(p.java, stage, tmp, v)
}

func TestManualProbePostgres16(t *testing.T) {
	port, secret, java := os.Getenv("MRR_TEST_EPHEMERAL_PORT"), os.Getenv("MRR_TEST_EPHEMERAL_SECRET"), os.Getenv("MRR_TEST_JAVA")
	if !validPort(port) || secret == "" || java == "" || os.Getenv("MRR_TEST_DRIVER") == "" {
		t.Skip("requires an isolated local PostgreSQL 16 fixture")
	}
	pc, q, _ := installFixture(t, "jdbc")
	q.pc = &localDBFixture{pc, java}
	q.confirm = func(msg string) bool { return !strings.Contains(msg, secret) }
	d := scanBridge(q)
	cases := []struct{ name, want string }{
		{"empty_test", "通过"}, {"prepared_test", "通过"}, {"nonempty_test", "已有数据表"},
		{"denied_test", "权限不足"}, {"postgres", "系统库"},
	}
	if os.Getenv("MRR_TEST_EXTRA_SCHEMA") == "1" {
		cases = append(cases, struct{ name, want string }{"other_test", "已有数据表"})
	}
	for _, c := range cases {
		t.Run(c.name, func(t *testing.T) {
			input := values{javaKey: "local-jdk", jdbcKey: "jdbc:postgresql://127.0.0.1:" + port + "/" + c.name + "?currentSchema=app", dbUser: "mrr_probe", dbPass: secret}
			row, e := d.live.ValidateDatabase(q.root, q.chosen.Hash, input)
			if e != nil || !strings.Contains(row.Detail, c.want) {
				t.Fatal("unexpected result", e, row)
			}
			report, e := d.Diagnose(ScanRequest{Root: q.root})
			if e != nil {
				t.Fatal(e)
			}
			for _, s := range []string{secret, c.name, "127.0.0.1", "mrr_probe", q.root, java} {
				if strings.Contains(report.Text, s) {
					t.Fatal("sensitive content in report")
				}
			}
		})
	}
	if !freshTarget(q.root) || pc.registered != 0 || pc.scheduled {
		t.Fatal("installation triggered by probe")
	}
}
