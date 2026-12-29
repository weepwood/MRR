package main

import (
	"bytes"
	"context"
	"crypto/sha256"
	"errors"
	w "golang.org/x/sys/windows"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"slices"
	"strings"
	"time"
)

const dutyBinary = "MRR-Manager.exe"

var dutyJobs = []struct{ name, mode string }{{"MRR-Manager-Collector", "--watch-collect"}, {"MRR-Manager-Reminder", "--watch-remind"}}

func dutyLock() (func(), error) {
	h, e := w.CreateMutex(nil, false, ptr(`Global\MRR-Manager-Watch-State-v1`))
	if e != nil {
		if h != 0 {
			w.CloseHandle(h)
		}
		return nil, errors.New("值守采集中或无法取得互斥，请稍后刷新")
	}
	return func() { w.CloseHandle(h) }, nil
}

// Foreground actions fail fast. Workers may coincide after a missed trigger.
func workerLock() (func(), error) {
	deadline := time.Now().Add(22 * time.Second)
	for {
		release, e := dutyLock()
		if e == nil || time.Now().After(deadline) {
			return release, e
		}
		time.Sleep(300 * time.Millisecond)
	}
}
func boundWatch(root string) bool {
	home, e := dutyHome(false)
	if e != nil || !isWatchLocal(root) {
		return false
	}
	path := filepath.Join(home, "instance.txt")
	s, e := readRegular(path, 4096)
	return e == nil && privatePath(path, false) && same(root, s)
}
func isWatchLocal(p string) bool {
	return localPath(p) && !strings.Contains(p, "%") && w.GetDriveType(ptr(p[:3])) == w.DRIVE_FIXED
}
func volumeInfo(path string) (string, uint64, uint64) {
	if !isWatchLocal(path) || !normalTree(path) {
		return "", 0, 0
	}
	var size, free uint64
	if w.GetDiskFreeSpaceEx(ptr(path), nil, &size, &free) != nil {
		return "", 0, 0
	}
	return strings.ToUpper(path[:1]), size, free
}
func dutyHome(create bool) (string, error) {
	base, e := w.KnownFolderPath(w.FOLDERID_ProgramFiles, 0)
	if e != nil || !isWatchLocal(base) || !normalTree(base) {
		return "", errDuty
	}
	home := filepath.Join(base, "MRR-LocalWatch")
	if _, e = os.Lstat(home); os.IsNotExist(e) && create {
		if newPrivateDir(home) != nil {
			return "", errDuty
		}
	}
	if !normalTree(home) || !privatePath(home, true) {
		return "", errDuty
	}
	return home, nil
}
func scheduler(args ...string) ([]byte, error) {
	sys, e := w.GetSystemDirectory()
	if e != nil {
		return nil, e
	}
	ctx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, filepath.Join(sys, "schtasks.exe"), args...)
	hideCommand(cmd)
	cmd.Dir = sys
	return cmd.Output()
}
func ownedJob(name, mode, file string) bool {
	raw, e := scheduler("/Query", "/TN", name, "/XML")
	return e == nil && ownsXML(raw, file, mode)
}
func putWatchBinary(home string) error {
	exe, e := os.Executable()
	if e != nil {
		return errDuty
	}
	from, e := os.Open(exe)
	if e != nil {
		return e
	}
	defer from.Close()
	p := filepath.Join(home, dutyBinary)
	if _, e = os.Lstat(p); e == nil && !privatePath(p, false) {
		return errDuty
	}
	temp := filepath.Join(home, "watch-"+randomText(9)+".tmp")
	dest, e := newPrivateFile(temp)
	if e != nil {
		return e
	}
	defer os.Remove(temp)
	h := sha256.New()
	n, cp := io.Copy(io.MultiWriter(dest, h), from)
	syncErr := dest.Sync()
	closeErr := dest.Close()
	if cp != nil || n == 0 || syncErr != nil || closeErr != nil {
		return errDuty
	}
	check, e := os.Open(temp)
	if e != nil {
		return errDuty
	}
	verify := sha256.New()
	_, e = io.Copy(verify, check)
	check.Close()
	if e != nil || !bytes.Equal(h.Sum(nil), verify.Sum(nil)) || os.Rename(temp, p) != nil || !privatePath(p, false) {
		return errDuty
	}
	return nil
}
func installDuty(root string) error {
	home, e := dutyHome(true)
	if e != nil || !isWatchLocal(root) || !normalTree(root) {
		return errDuty
	}
	file := filepath.Join(home, dutyBinary)
	for _, job := range dutyJobs {
		if _, e = scheduler("/Query", "/TN", job.name, "/XML"); e == nil {
			return errors.New("发现同名任务，禁止覆盖。请先核实任务归属")
		}
	}
	if e = putWatchBinary(home); e != nil {
		return errors.New("无法核实或复制管理器到受限目录")
	}
	if e = storeRecord(home, "instance.txt", root); e != nil {
		return e
	}
	installed := 0
	complete := false
	defer func() {
		if !complete {
			for _, j := range dutyJobs[:installed] {
				if ownedJob(j.name, j.mode, file) {
					_, _ = scheduler("/Delete", "/TN", j.name, "/F")
				}
			}
		}
	}()
	for _, job := range dutyJobs {
		tmp := filepath.Join(home, job.name+".xml")
		if e = writeNew(tmp, string(dutyXML(file, job.mode))); e != nil {
			return errDuty
		}
		_, e = scheduler("/Create", "/TN", job.name, "/XML", tmp)
		_ = os.Remove(tmp)
		if e == nil {
			installed++
		}
		if e != nil || !ownedJob(job.name, job.mode, file) {
			return errors.New("计划任务注册或回读失败。请检查任务计划程序中的 MRR-Manager 任务和策略，勿重复注册")
		}
	}
	complete = true
	return nil
}
func removeDuty(root string) error {
	home, e := dutyHome(false)
	if e != nil {
		return e
	}
	owner, e := readRegular(filepath.Join(home, "instance.txt"), 4096)
	if e != nil || !same(root, owner) {
		return errDuty
	}
	file := filepath.Join(home, dutyBinary)
	var result error
	for _, job := range dutyJobs {
		if !ownedJob(job.name, job.mode, file) {
			result = errors.New("任务不存在或归属未核实，未删除未核实项，请人工核查")
			continue
		}
		if _, e = scheduler("/Delete", "/TN", job.name, "/F"); e != nil {
			result = errors.New("状态已停用，任务移除失败。请管理员核实计划任务")
		}
	}
	return result
}
func dutyCLI() bool {
	if len(os.Args) != 2 || (os.Args[1] != "--watch-collect" && os.Args[1] != "--watch-remind") {
		return false
	}
	token, e := w.GetCurrentProcessToken().GetTokenUser()
	if e != nil || !token.User.Sid.IsWellKnown(w.WinLocalSystemSid) {
		os.Exit(40)
	}
	home, e := dutyHome(false)
	exe, ex := os.Executable()
	if e != nil || ex != nil || !same(exe, filepath.Join(home, dutyBinary)) || !privatePath(exe, false) {
		os.Exit(41)
	}
	root, e := readRegular(filepath.Join(home, "instance.txt"), 4096)
	if e != nil || !boundWatch(root) || !normalTree(root) {
		os.Exit(42)
	}
	if e = runDuty(root, os.Args[1] == "--watch-remind"); e != nil {
		os.Exit(43)
	}
	return true
}
func runDuty(root string, remind bool) error {
	dir, e := dutyDir(root, false)
	if e != nil || dir == "" {
		return errDuty
	}
	release, e := workerLock()
	if e != nil {
		return e
	}
	d, e := readDuty(dir)
	if e != nil || !d.Enabled {
		release()
		return e
	}
	now := time.Now()
	if remind {
		d.Sender = now.Format(time.DateTime)
		d.clock(now)
		ids := d.waiting(now)
		if elapsed(now, d.LastReminder) < 5*time.Minute {
			ids = nil
		}
		e = d.save(dir)
		release()
		if e != nil || len(ids) == 0 {
			return e
		}
		who, yes := notifyDuty()
		if who == "" {
			return nil
		}
		release, e = workerLock()
		if e != nil {
			return e
		}
		defer release()
		next, e := readDuty(dir)
		if e != nil || !next.Enabled || d.Started != next.Started {
			return e
		}
		next.receipt(ids, who, yes, time.Now())
		next.LastReminder = now.Format(time.DateTime)
		for _, pending := range next.waiting(time.Now()) {
			if !slices.Contains(ids, pending) {
				next.LastReminder = ""
				break
			}
		}
		return next.save(dir)
	}
	defer release()
	if d.Heart != "" && elapsed(now, d.Heart) < time.Duration(d.Rules.Minutes)*time.Minute-5*time.Second {
		return nil
	}
	job := task{root: root, pc: windowsPC{}}
	if base, err := w.KnownFolderPath(w.FOLDERID_ProgramFiles, 0); err == nil {
		job.pg = pgTools{bin: filepath.Join(base, "PostgreSQL", "16", "bin")}
	}
	d.collect(job, true, now)
	return d.save(dir)
}
