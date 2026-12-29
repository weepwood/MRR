package main

import (
	"os"

	w "golang.org/x/sys/windows"
)

// Read and mark the exact same, unshared normal file for deletion. A
// conflicting writer, link, reparse point or changed digest stops rotation.
func removeVerifiedDump(path string, a Archive) error {
	before, e := archiveInfo(path)
	if e != nil || before.Size() != a.Size {
		return rotationErr
	}
	// Windows may defer resolving the file ID from Lstat until SameFile.
	// Resolve it before taking the exclusive handle.
	if !os.SameFile(before, before) {
		return rotationErr
	}
	h, e := w.CreateFile(ptr(path), w.GENERIC_READ|w.DELETE, 0, nil, w.OPEN_EXISTING, w.FILE_FLAG_OPEN_REPARSE_POINT, 0)
	if e != nil {
		return rotationErr
	}
	f := os.NewFile(uintptr(h), path)
	defer f.Close()
	var info w.ByHandleFileInformation
	normal := func() bool {
		return w.GetFileInformationByHandle(h, &info) == nil && info.NumberOfLinks == 1 && info.FileAttributes&(w.FILE_ATTRIBUTE_REPARSE_POINT|w.FILE_ATTRIBUTE_DIRECTORY) == 0
	}
	current, e := f.Stat()
	if e != nil || !normal() || !os.SameFile(before, current) || !matchesDump(f, a) || !normal() {
		return rotationErr
	}
	value := byte(1)
	if w.SetFileInformationByHandle(h, w.FileDispositionInfo, &value, 1) != nil || f.Close() != nil {
		return rotationErr
	}
	if _, e = os.Lstat(path); !os.IsNotExist(e) {
		return rotationErr
	}
	return nil
}
