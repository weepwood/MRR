package main

import (
	"archive/zip"
	"bytes"
	"crypto/sha256"
	"errors"
	"fmt"
	"io"
	"mrr.local/manager/internal/pgdist"
	"os"
	"path/filepath"
	"strings"
)

var errRuntime = errors.New("PostgreSQL 16 离线组件缺失或校验失败。保留原安装，请使用完整管理器检查")
var singlePayload func() ([]byte, error)

// Only the pinned runtime in the signed-off distribution may be expanded.
// Program Files supplies inherited read/execute access for the service.
func materializePG(data []byte, dir string, create bool) error {
	if fmt.Sprintf("%x", sha256.Sum256(data)) != pgdist.Payload || !normalTree(dir) {
		return errRuntime
	}
	z, e := zip.NewReader(bytes.NewReader(data), int64(len(data)))
	if e != nil {
		return errRuntime
	}
	expected := map[string]bool{}
	for _, f := range z.File {
		name := filepath.FromSlash(f.Name)
		if !filepath.IsLocal(name) || strings.Contains(name, ":") || !f.Mode().IsRegular() {
			return errRuntime
		}
		path := filepath.Join(dir, name)
		if create && os.MkdirAll(filepath.Dir(path), 0755) != nil {
			return errRuntime
		}
		if !normalTree(filepath.Dir(path)) {
			return errRuntime
		}
		in, e := f.Open()
		if e != nil {
			return errRuntime
		}
		sum := sha256.New()
		var dest io.Writer = sum
		var file *os.File
		if create {
			file, e = os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0755)
			if e != nil {
				in.Close()
				return errRuntime
			}
			dest = io.MultiWriter(file, sum)
		}
		n, e := io.Copy(dest, in)
		in.Close()
		if file != nil && file.Close() != nil {
			return errRuntime
		}
		if e != nil || uint64(n) != f.UncompressedSize64 {
			return errRuntime
		}
		fi, e := os.Lstat(path)
		if e != nil || !fi.Mode().IsRegular() || fi.Size() != n {
			return errRuntime
		}
		disk, e := os.Open(path)
		if e != nil {
			return errRuntime
		}
		actual := sha256.New()
		_, e = io.Copy(actual, disk)
		disk.Close()
		if e != nil || !bytes.Equal(actual.Sum(nil), sum.Sum(nil)) {
			return errRuntime
		}
		expected[path] = true
	}
	return filepath.WalkDir(dir, func(path string, f os.DirEntry, e error) error {
		if e != nil || f.IsDir() && !plainDir(path) || !f.IsDir() && !expected[path] {
			return errRuntime
		}
		return nil
	})
}
