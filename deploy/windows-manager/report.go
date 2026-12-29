package main

import (
	"errors"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Accept only the opaque scan ID. The native save dialog supplies the
// destination and the cached Go preview supplies every byte of content.
func (d *Desktop) SaveReport(id string) (bool, error) {
	if d.smoke || !d.busy.TryLock() {
		return false, errBusy
	}
	defer d.busy.Unlock()
	if d.reportRoot != "" && (d.live == nil || !d.live.job.mayReadHistory(d.reportRoot)) {
		return false, errors.New("权限或实例已变化，请重新预览")
	}
	if id == "" || id != d.report.ID || d.report.Text == "" || d.saveAs == nil {
		return false, errors.New("报告已失效，请重新检查")
	}
	name := "MRR-check-" + time.Now().Format("20060102-150405") + ".txt"
	path, e := d.saveAs(name)
	if e != nil {
		return false, errors.New("无法打开保存窗口")
	}
	if path == "" {
		return false, nil
	}
	if d.reportRoot != "" && (d.live == nil || !d.live.job.mayReadHistory(d.reportRoot)) {
		return false, errors.New("权限或实例已变化，请重新预览")
	}
	if filepath.Ext(path) == "" {
		path += ".txt"
	}
	if !filepath.IsAbs(path) || !strings.EqualFold(filepath.Ext(path), ".txt") || !validEntry(filepath.Base(path)) || filepath.Clean(path) != path ||
		(d.validOutput != nil && !d.validOutput(path)) {
		return false, errors.New("请在本机选择普通目录，保存为新的 TXT 文件")
	}
	f, e := os.OpenFile(path, os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if e != nil {
		return false, errors.New("无法新建报告，请更换文件名或检查目录权限。已有文件不会被覆盖")
	}
	_, e = f.WriteString(d.report.Text)
	if e == nil {
		e = f.Sync()
	}
	if f.Close() != nil || e != nil {
		_ = os.Remove(path)
		return false, errors.New("写入失败，请检查权限和磁盘空间")
	}
	return true, nil
}
