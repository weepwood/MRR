package main

import (
	"bytes"
	"errors"
	"io"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"mrr.local/manager/internal/webview2"
)

func TestRuntimeStartup(t *testing.T) {
	const ready = "159.0.4402.78"
	cases := []struct {
		name, initial, second, after string
		smoke, elevated, admin       bool
		failure                      string
		exit                         int
		want                         string
		proceed                      bool
		reject                       bool
	}{
		{name: "already installed", initial: ready, want: "probe", proceed: true},
		{name: "newer version left alone", initial: "178.0.0.0", want: "probe", proceed: true},
		{name: "smoke on installed", initial: ready, smoke: true, want: "probe", proceed: true},
		{name: "smoke never installs", smoke: true, admin: true, want: "probe", reject: true},
		{name: "normal UAC handoff", want: "probe elevate"},
		{name: "declined", failure: "elevate", want: "probe elevate", reject: true},
		{name: "no elevation loop", elevated: true, want: "probe", reject: true},
		{name: "loader failed", failure: "probe", want: "probe", reject: true},
		{name: "garbled version", initial: "error", want: "probe", reject: true},
		{name: "preview channel alone", initial: "156.0.0.1 beta", want: "probe elevate"},
		{name: "concurrent operation", admin: true, failure: "lock", want: "probe lock", reject: true},
		{name: "other process installed", admin: true, second: ready, want: "probe lock probe unlock", proceed: true},
		{name: "install", admin: true, after: ready, want: "probe lock probe install probe unlock", proceed: true},
		{name: "outdated", admin: true, initial: "98.0.3.0", second: "98.0.3.0", after: ready, want: "probe lock probe install probe unlock", proceed: true},
		{name: "elevated", admin: true, elevated: true, after: ready, want: "probe lock probe install probe unlock", proceed: true},
		{name: "invalid signature or file", admin: true, failure: "install", want: "probe lock probe install unlock", reject: true},
		{name: "installer failed", admin: true, exit: 1603, want: "probe lock probe install unlock", reject: true},
		{name: "restart needed", admin: true, exit: 3010, want: "probe lock probe install unlock", reject: true},
		{name: "still missing", admin: true, want: "probe lock probe install" + strings.Repeat(" probe", 31) + " unlock", reject: true},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			var calls []string
			n := 0
			note := func(name string) error {
				calls = append(calls, name)
				if tc.failure == name {
					return errors.New(name)
				}
				return nil
			}
			b := bootOps{
				version: func() (string, error) {
					v := tc.after
					if n == 0 {
						v = tc.initial
					} else if n == 1 {
						v = tc.second
					}
					n++
					return v, note("probe")
				},
				admin:   func() bool { return tc.admin },
				elevate: func() error { return note("elevate") },
				lock:    func() (func(), error) { return func() { _ = note("unlock") }, note("lock") },
				install: func() (int, error) { return tc.exit, note("install") },
				delay:   func(time.Duration) {},
			}
			ok, err := b.ensure(tc.smoke, tc.elevated)
			if ok != tc.proceed || (err != nil) != tc.reject || strings.Join(calls, " ") != tc.want {
				t.Fatalf("proceed=%t err=%v calls=%v", ok, err, calls)
			}
		})
	}
}

func TestOfflinePayloadRejection(t *testing.T) {
	if webview2.Verify(strings.NewReader("web bootstrapper")) == nil {
		t.Fatal("accepted truncated installer")
	}
	path := filepath.Join(t.TempDir(), "payload")
	data := bytes.Repeat([]byte{1}, 4096)
	if err := os.WriteFile(path, data, 0600); err != nil {
		t.Fatal(err)
	}
	if err := verifyBundledInstaller(data, path); err == nil {
		t.Fatal("accepted partial PE payload")
	}
	if e := os.Truncate(path, webview2.Size); e != nil {
		t.Fatal(e)
	}
	if webview2.Check(path) == nil {
		t.Fatal("accepted wrong digest at correct size")
	}
	if managerCopyLimit <= webview2.Size+(32<<20) {
		t.Fatal("manager copy allowance too small")
	}
	if copyNew(path, path+".copy") == nil {
		t.Fatal("ordinary file limit was relaxed")
	}
}

func TestPinnedInstallerIfPrepared(t *testing.T) {
	path := filepath.Join("build", webview2.Name)
	if _, e := os.Stat(path); os.IsNotExist(e) {
		t.Skip("offline payload is only required for desktop builds")
	}
	if e := webview2.Check(path); e != nil {
		t.Fatal(e)
	}
	file, e := os.Open(path)
	if e != nil {
		t.Fatal(e)
	}
	defer file.Close()
	header := make([]byte, 2)
	if _, e = io.ReadFull(file, header); e != nil || string(header) != "MZ" {
		t.Fatal("missing executable header")
	}
}
