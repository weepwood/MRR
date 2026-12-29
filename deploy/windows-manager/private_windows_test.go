package main

import (
	w "golang.org/x/sys/windows"
	"path/filepath"
	"testing"
	"unsafe"
)

func TestWindowsPrivateFilesAndDirectories(t *testing.T) {
	if !(windowsPC{}).admin() {
		t.Fatal("Windows ACL rehearsal requires an elevated disposable runner")
	}
	root := filepath.Join(t.TempDir(), "protected")
	if e := newPrivateDir(root); e != nil {
		t.Fatal(e)
	}
	file := filepath.Join(root, "credential.txt")
	if e := writeNew(file, "synthetic"); e != nil {
		t.Fatal(e)
	}
	if writeNew(file, "replacement") == nil {
		t.Fatal("overwrote existing file")
	}
	for _, path := range []string{root, file} {
		sd, e := w.GetNamedSecurityInfo(path, w.SE_FILE_OBJECT, w.DACL_SECURITY_INFORMATION)
		if e != nil {
			t.Fatal(e)
		}
		acl, _, e := sd.DACL()
		if e != nil || acl == nil || acl.AceCount != 2 {
			t.Fatal("expected two private access rules")
		}
		admin, system := false, false
		for i := uint32(0); i < 2; i++ {
			var ace *w.ACCESS_ALLOWED_ACE
			if w.GetAce(acl, i, &ace) != nil || ace.Header.AceType != w.ACCESS_ALLOWED_ACE_TYPE {
				t.Fatal("unexpected ACL entry")
			}
			sid := (*w.SID)(unsafe.Pointer(&ace.SidStart))
			admin = admin || sid.IsWellKnown(w.WinBuiltinAdministratorsSid)
			system = system || sid.IsWellKnown(w.WinLocalSystemSid)
		}
		if !admin || !system {
			t.Fatal("unexpected access granted")
		}
	}
}
