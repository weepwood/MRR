//go:build !windows

package main

import "os"

// Exercise the release layout on non-Windows test runners.
func releaseLink(target, link string) error { return os.Symlink(target, link) }
