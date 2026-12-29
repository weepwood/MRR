//go:build !windows

package main

import "os"

func dutyLock() (func(), error)                    { return func() {}, nil }
func isWatchLocal(p string) bool                   { return false }
func volumeInfo(p string) (string, uint64, uint64) { return "", 0, 0 }
func installDuty(string) error                     { return os.ErrPermission }
func removeDuty(string) error                      { return os.ErrPermission }
func boundWatch(string) bool                       { return false }
func revokeDaily(string) error                     { return nil }
func planCLI() bool                                { return false }
func dutyCLI() bool                                { return false }
