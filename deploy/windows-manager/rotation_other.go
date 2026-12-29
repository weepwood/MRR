//go:build !windows

package main

import (
	"os"
	"syscall"
)

// Used by isolated filesystem tests. macOS exposes no live plan binding.
func removeVerifiedDump(path string, a Archive) error {
	fi, e := archiveInfo(path)
	if e != nil {
		return rotationErr
	}
	st, ok := fi.Sys().(*syscall.Stat_t)
	if !ok || st.Nlink != 1 {
		return rotationErr
	}
	f, e := os.Open(path)
	if e != nil {
		return rotationErr
	}
	defer f.Close()
	if !matchesDump(f, a) {
		return rotationErr
	}
	after, e := archiveInfo(path)
	if e != nil || !os.SameFile(fi, after) || fi.ModTime() != after.ModTime() {
		return rotationErr
	}
	return os.Remove(path)
}
