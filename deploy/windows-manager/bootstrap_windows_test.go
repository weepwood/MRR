//go:build desktop

package main

import (
	"errors"
	"os"
	"path/filepath"
	"testing"

	"mrr.local/manager/internal/webview2"
)

// Use the release payload and real system trust API on a Windows runner,
// without launching an installer or changing the machine's runtime.
func TestWindowsOfflineStaging(t *testing.T) {
	var path string
	code, err := withVerifiedInstaller(func(file string) (int, error) {
		path = file
		if filepath.Base(file) != webview2.Name {
			t.Fatal("unexpected payload name")
		}
		if f, e := os.OpenFile(file, os.O_WRONLY, 0); e == nil {
			f.Close()
			t.Fatal("payload was writable during installation")
		}
		return 1603, nil
	})
	if err != nil || code != 1603 || path == "" {
		t.Fatal("local staging or signature failure", code, err)
	}
	if _, e := os.Stat(filepath.Dir(path)); !errors.Is(e, os.ErrNotExist) {
		t.Fatal("installer cleanup failed", e)
	}
}
