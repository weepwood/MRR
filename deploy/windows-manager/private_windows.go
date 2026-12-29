package main

import (
	w "golang.org/x/sys/windows"
	"os"
	"unsafe"
)

func restricted(directory bool) (*w.SecurityAttributes, error) {
	sddl := "O:BAG:BAD:P(A;;FA;;;SY)(A;;FA;;;BA)"
	if directory {
		sddl = "O:BAG:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)"
	}
	sd, e := w.SecurityDescriptorFromString(sddl)
	if e != nil {
		return nil, e
	}
	sa := &w.SecurityAttributes{SecurityDescriptor: sd}
	sa.Length = uint32(unsafe.Sizeof(*sa))
	return sa, nil
}
func newPrivateDir(path string) error {
	sa, e := restricted(true)
	if e != nil {
		return e
	}
	return w.CreateDirectory(ptr(path), sa)
}
func newPrivateFile(path string) (*os.File, error) {
	sa, e := restricted(false)
	if e != nil {
		return nil, e
	}
	h, e := w.CreateFile(ptr(path), w.GENERIC_WRITE, 0, sa, w.CREATE_NEW, w.FILE_ATTRIBUTE_NORMAL, 0)
	if e != nil {
		return nil, e
	}
	return os.NewFile(uintptr(h), path), nil
}
