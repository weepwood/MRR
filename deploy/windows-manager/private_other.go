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
