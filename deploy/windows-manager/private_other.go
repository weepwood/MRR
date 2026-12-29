//go:build !windows

package main

import (
	"os"
	"os/exec"
)

func hideCommand(*exec.Cmd) {}

func newPrivateFile(path string) (*os.File, error) {
	return os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
}
func newPrivateDir(path string) error { return os.Mkdir(path, 0700) }

func trialDirectory(path string) error { return newPrivateDir(path) }
func privatePath(path string, dir bool) bool {
	info, e := os.Lstat(path)
	return e == nil && info.IsDir() == dir && (dir || info.Mode().IsRegular()) && info.Mode().Perm()&0077 == 0
}
