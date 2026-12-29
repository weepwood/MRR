package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func TestDesktopSchemaAndZIP(t *testing.T) {
	d := Desktop{}
	s := d.Schema()
	if len(s.Fields) != 20 || len(s.Readonly) != 35 {
		t.Fatal("unexpected field mapping", len(s.Fields), len(s.Readonly))
	}
	if d.Check(map[string]string{dbPass: "line\nserver.port=4321"}, nil, false) == "" || d.Check(map[string]string{dbPass: "sample"}, nil, false) != "" {
		t.Fatal("policy mismatch")
	}
	f := filepath.Join(t.TempDir(), "bad.zip")
	os.WriteFile(f, []byte("not a zip"), 0600)
	if inspectZIP(f, func(s string) { t.Log(s) }, nil).Error == "" {
		t.Fatal("corrupt archive accepted")
	}
	if in := os.Getenv("MRR_TEST_PREVIEW_ZIP"); in != "" {
		v := inspectZIP(in, func(s string) { t.Log(s) }, nil)
		if v.Error != "" || len(v.Hash) != 64 || !strings.Contains(v.Manager, "x64") {
			t.Fatal("valid archive rejected", v.Error)
		}
	}
	if out := os.Getenv("MRR_TEST_SCHEMA"); out != "" {
		b, _ := json.Marshal(s)
		if e := os.WriteFile(out, b, 0600); e != nil {
			t.Fatal(e)
		}
	}
}
