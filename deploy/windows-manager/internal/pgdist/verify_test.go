package pgdist

import (
	"crypto/sha256"
	"fmt"
	"os"
	"path/filepath"
	"testing"
)

func TestCachedPayload(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "pg16.zip")
	if !os.IsNotExist(CheckPayload(path)) {
		t.Fatal("missing cache must allow cold preparation")
	}
	digest := fmt.Sprintf("%x", sha256.Sum256([]byte("abcd")))
	for _, bytes := range []string{"", "abc", "abcde", "abce", "abcd"} {
		if err := os.WriteFile(path, []byte(bytes), 0600); err != nil {
			t.Fatal(err)
		}
		err := verifyFile(path, 4, digest)
		if (err == nil) != (bytes == "abcd") || os.IsNotExist(err) {
			t.Fatalf("unexpected cache decision for %q: %v", bytes, err)
		}
	}
	if CheckPayload(path) == nil || CheckPayload(dir) == nil {
		t.Fatal("non-pinned files and directories must fail closed")
	}
	link := filepath.Join(dir, "alias")
	if err := os.Symlink(path, link); err == nil {
		if verifyFile(link, 4, digest) == nil {
			t.Fatal("symlink accepted")
		}
	} else {
		t.Logf("symlink creation unavailable: %v", err)
	}
}
