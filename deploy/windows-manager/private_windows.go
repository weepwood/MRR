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

// PostgreSQL drops the elevated token on Windows. Only the temporary
// trial tree additionally grants access to this operator's own SID.
func trialDirectory(path string) error {
	u, err := w.GetCurrentProcessToken().GetTokenUser()
	if err != nil {
		return err
	}
	sd, err := w.SecurityDescriptorFromString("O:BAG:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;FA;;;" + u.User.Sid.String() + ")")
	if err != nil {
		return err
	}
	sa := &w.SecurityAttributes{SecurityDescriptor: sd}
	sa.Length = uint32(unsafe.Sizeof(*sa))
	return w.CreateDirectory(ptr(path), sa)
}
func privatePath(path string, dir bool) bool {
	info, e := os.Lstat(path)
	if e != nil || info.IsDir() != dir || (!dir && !info.Mode().IsRegular()) || dir && !plainDir(path) {
		return false
	}
	sd, e := w.GetNamedSecurityInfo(path, w.SE_FILE_OBJECT, w.DACL_SECURITY_INFORMATION)
	if e != nil {
		return false
	}
	acl, _, e := sd.DACL()
	if e != nil || acl == nil || acl.AceCount == 0 {
		return false
	}
	for i := uint32(0); i < uint32(acl.AceCount); i++ {
		var ace *w.ACCESS_ALLOWED_ACE
		if w.GetAce(acl, i, &ace) != nil || ace.Header.AceType != w.ACCESS_ALLOWED_ACE_TYPE {
			return false
		}
		sid := (*w.SID)(unsafe.Pointer(&ace.SidStart))
		if !sid.IsWellKnown(w.WinBuiltinAdministratorsSid) && !sid.IsWellKnown(w.WinLocalSystemSid) {
			return false
		}
	}
	return true
}
