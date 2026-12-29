package main

import (
	"crypto/rand"
	"encoding/base64"
	"errors"
	"os"
	"path/filepath"
	"time"
)

func randomText(n int) string {
	b := make([]byte, n)
	rand.Read(b)
	return base64.RawURLEncoding.EncodeToString(b)
}

// Create restricted files exclusively, even for the temporary copies.
// Never expose a replacement secret under an inherited public ACL.
func writeNew(path, text string) error {
	f, e := newPrivateFile(path)
	if e != nil {
		return errors.New("无法独占创建受保护文件")
	}
	_, e = f.WriteString(text)
	if e == nil {
		e = f.Sync()
	}
	if ce := f.Close(); e != nil || ce != nil {
		return errors.New("写入或同步受保护文件失败")
	}
	if !exactFile(path, text) {
		return errors.New("文件回读失败")
	}
	return nil
}
func exactFile(path, text string) bool {
	fi, e := os.Lstat(path)
	if e != nil || !fi.Mode().IsRegular() || fi.Size() != int64(len(text)) {
		return false
	}
	b, e := os.ReadFile(path)
	return e == nil && string(b) == text
}

func commitChanges(root string, before configPair, changed map[string]string, replace func(string, string) error) error {
	id := time.Now().UTC().Format("20060102T150405Z") + "-" + randomText(6)
	backup := filepath.Join(root, "secrets", "config-backup-"+id)
	if newPrivateDir(backup) != nil {
		return errors.New("无法创建受限备份目录，未写入配置")
	}
	old := map[string]string{prodFile: before.prod, secretFile: before.secret}
	order := []string{prodFile, secretFile}
	temp := map[string]string{}
	for _, key := range order {
		if writeNew(filepath.Join(backup, filepath.Base(key)), old[key]) != nil {
			return errors.New("受限备份失败，未写入配置")
		}
		if content, ok := changed[key]; ok {
			temp[key] = filepath.Join(root, filepath.Dir(key), ".mrr-"+id+".tmp")
			if e := writeNew(temp[key], content); e != nil {
				return e
			}
			defer os.Remove(temp[key])
		}
	}
	if now, e := readPair(root); e != nil || before != now {
		return errors.New("备份时配置已被修改，拒绝覆盖")
	}
	var done []string
	restore := func() error {
		for i := len(done) - 1; i >= 0; i-- {
			key := done[i]
			path := filepath.Join(root, key)
			if !exactFile(path, changed[key]) || writeNew(temp[key], old[key]) != nil || os.Rename(temp[key], path) != nil || !exactFile(path, old[key]) {
				return errors.New("配置写入中断，需人工核对 secrets 下的备份 " + filepath.Base(backup))
			}
		}
		return errors.New("保存中断，已撤销本次替换，请核对配置占用及文件版本")
	}
	for _, key := range order {
		if _, ok := changed[key]; !ok {
			continue
		}
		path := filepath.Join(root, key)
		if !exactFile(path, old[key]) || replace(temp[key], path) != nil {
			return restore()
		}
		done = append(done, key)
		if !exactFile(path, changed[key]) {
			return restore()
		}
	}
	return nil
}
