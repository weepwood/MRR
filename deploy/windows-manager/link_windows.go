package main

import (
	"encoding/binary"
	"errors"
	"os"
	"path/filepath"
	"unicode/utf16"

	w "golang.org/x/sys/windows"
)

// Keep the mklink /J directory contract used by the existing Windows releases.
// The new junction is built in our private switch directory, never on top of current.
func releaseLink(target, link string) error {
	target = filepath.Clean(target)
	if !localPath(target) || !plainDir(target) {
		return errors.New("目标必须是本机发布目录")
	}
	sub := utf16.Encode([]rune(`\??\` + target))
	printName := utf16.Encode([]rune(target))
	data := make([]byte, 16+2*(len(sub)+len(printName)+2))
	if len(data) > w.MAXIMUM_REPARSE_DATA_BUFFER_SIZE {
		return errors.New("目标路径过长")
	}
	le := binary.LittleEndian
	le.PutUint32(data, w.IO_REPARSE_TAG_MOUNT_POINT)
	le.PutUint16(data[4:], uint16(len(data)-8))
	le.PutUint16(data[10:], uint16(len(sub)*2))
	le.PutUint16(data[12:], uint16((len(sub)+1)*2))
	le.PutUint16(data[14:], uint16(len(printName)*2))
	for i, v := range sub {
		le.PutUint16(data[16+2*i:], v)
	}
	for i, v := range printName {
		le.PutUint16(data[18+2*len(sub)+2*i:], v)
	}
	if e := os.Mkdir(link, 0700); e != nil {
		return e
	}
	h, e := w.CreateFile(ptr(link), w.GENERIC_WRITE, 0, nil, w.OPEN_EXISTING, w.FILE_FLAG_BACKUP_SEMANTICS|w.FILE_FLAG_OPEN_REPARSE_POINT, 0)
	if e != nil {
		_ = os.Remove(link)
		return e
	}
	var n uint32
	e = w.DeviceIoControl(h, w.FSCTL_SET_REPARSE_POINT, &data[0], uint32(len(data)), nil, 0, &n, nil)
	w.CloseHandle(h)
	dest, err := os.Readlink(link)
	if e != nil || err != nil || !same(dest, target) {
		_ = os.Remove(link)
		return errors.New("创建 Windows 目录联接失败")
	}
	return nil
}
