package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func mustWrite(t *testing.T, p, text string) {
	t.Helper()
	if err := os.MkdirAll(filepath.Dir(p), 0700); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(p, []byte(text), 0600); err != nil {
		t.Fatal(err)
	}
}
func TestSecretsNeverRendered(t *testing.T) {
	r := t.TempDir()
	const sensitive = "NEVER_DISPLAY_THIS"
	mustWrite(t, filepath.Join(r, prodFile), "\ufeffserver.port=18045\nmanagement.server.port=18046\nspring.datasource.url=jdbc:postgresql://u:"+sensitive+"@host/db?password="+sensitive+"\nimage.basePath=D:/"+sensitive+"\ncustom="+sensitive)
	mustWrite(t, filepath.Join(r, secretFile), "JWT_SECRET_KEY="+sensitive+"\nspring.datasource.password=CHANGE_ME_DB\nimage.password="+sensitive+"\nserver.port="+sensitive)
	c := readConfig(r)
	if strings.Contains(c.text(""), sensitive) || !strings.Contains(c.text(""), "占位") || c.ready() {
		t.Fatal("敏感内容或占位状态处理错误")
	}
	if !strings.Contains(c.text("数据库"), "spring.datasource.password") || strings.Contains(c.text("数据库"), "image.password") {
		t.Fatal("过滤失败")
	}
}
func TestEntryValidation(t *testing.T) {
	for _, n := range []string{"../app", "a\\b", "/a", "C:/x", "x:alt", "./x", "con", "Nul.exe", "a./b", "a /p", "a//b", "x/../app", "a\x00b"} {
		if validEntry(n) {
			t.Error("unsafe", n)
		}
	}
	if !validEntry("frontend/assets/文件-01.js") {
		t.Fatal("valid file rejected")
	}
}
func TestIdentity(t *testing.T) {
	m := manifest{Version: "1.2.18", Commit: strings.Repeat("a", 40)}
	for _, id := range []string{"", "a", "aaabbbb", strings.Repeat("a", 41)} {
		if m.matches("1.2.18", id) {
			t.Fatal(id)
		}
	}
	if !m.matches("1.2.18", "aaaaaaa") || m.matches("1.2.19", "aaaaaaa") {
		t.Fatal("version mismatch")
	}
}

func TestManagerIdentity(t *testing.T) {
	old := bundleRelease
	defer func() { bundleRelease = old }()
	bundleRelease = "1.2.18@" + strings.Repeat("a", 40)
	if !strings.Contains(managerTitle(), "v1.2.18  aaaaaaaa") {
		t.Fatal("release origin missing")
	}
	bundleRelease = ""
	if strings.Contains(managerTitle(), "随包") {
		t.Fatal("standalone build claims an application release")
	}
}
