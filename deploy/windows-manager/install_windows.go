package main

import (
	"context"
	"errors"
	w "golang.org/x/sys/windows"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

var rootPattern = regexp.MustCompile(`^[a-zA-Z]:\\[a-zA-Z0-9_-]+(\\[a-zA-Z0-9_-]+)*$`)
var java21 = regexp.MustCompile(`(?m)^JAVA_VERSION="21(?:\.[^"]*)?"\r?$`)

func validJavaHome(path string) bool {
	if !localPath(path) || !normalTree(path) || strings.ContainsAny(path, "&<>%\";") || filepath.Clean(path) != path || !plainDir(filepath.Join(path, "bin")) {
		return false
	}
	for _, name := range []string{"release", "bin/java.exe", "bin/javac.exe"} {
		info, e := os.Lstat(filepath.Join(path, name))
		if e != nil || !info.Mode().IsRegular() {
			return false
		}
	}
	body, e := smallFile(filepath.Join(path, "release"))
	return e == nil && java21.MatchString(body)
}
func javaDefault() string {
	if home := os.Getenv("JAVA_HOME"); validJavaHome(home) {
		return home
	}
	for _, vendor := range []string{"Java", "Eclipse Adoptium", "Microsoft", "Amazon Corretto"} {
		list, _ := filepath.Glob(filepath.Join(os.Getenv("ProgramFiles"), vendor, "*21*"))
		for _, path := range list {
			if validJavaHome(path) {
				return path
			}
		}
	}
	return ""
}
func validSetupRoot(root string) bool {
	return rootPattern.MatchString(root) && len(root) <= 70 && validEntry(filepath.ToSlash(root[3:]))
}
func fixedNTFS(root string) bool {
	if !localPath(root) {
		return false
	}
	vol := ptr(root[:3])
	var fs [32]uint16
	return w.GetDriveType(vol) == 3 && w.GetVolumeInformation(vol, nil, 0, nil, nil, nil, &fs[0], uint32(len(fs))) == nil && strings.EqualFold(w.UTF16ToString(fs[:]), "NTFS")
}
func scanLocal(root, java string) localFacts {
	f := localFacts{path: validSetupRoot(root), volume: fixedNTFS(root), java: validJavaHome(java)}
	if sys, e := w.GetSystemDirectory(); e == nil {
		dir := filepath.Join(sys, "Tasks")
		if _, err := os.Lstat(filepath.Join(dir, rotationTask)); err == nil {
			f.task = "conflict"
		} else if errors.Is(err, os.ErrNotExist) && plainDir(dir) {
			f.task = "clear"
		}
	}
	return f
}
func (windowsPC) preflight(root, java string) error {
	if !validSetupRoot(root) {
		return errors.New("新目录请使用本地盘符与英文、数字、下划线或短横线，如 C:\\MRR，最长 70 字符")
	}
	if !fixedNTFS(root) {
		return errors.New("需要本机固定 NTFS 磁盘")
	}
	if !validJavaHome(java) {
		return errors.New("请填写已安装的本机 JDK 21 根目录，须包含 java.exe、javac.exe 与 release")
	}
	sys, e := w.GetSystemDirectory()
	if e != nil {
		return errors.New("未识别 Windows 系统目录")
	}
	if quietRun(filepath.Join(sys, "schtasks.exe"), "/Query", "/TN", rotationTask) == nil {
		return errors.New("已有 MRR 日志轮转任务，请先确认原安装状态")
	}
	return nil
}
func (windowsPC) database(java, stage, tmp string, v values) error {
	return checkDatabase(filepath.Join(java, "bin", "java.exe"), stage, tmp, v)
}
func quietRun(exe string, args ...string) error {
	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, exe, args...)
	cmd.Dir = filepath.Dir(exe)
	hideCommand(cmd)
	return cmd.Run()
}
func (windowsPC) register(root, id string) error {
	if id != backend && id != gateway {
		return errors.New("未知服务")
	}
	exe := filepath.Join(root, "ops/services", strings.ToLower(id)+".exe")
	if quietRun(exe, "install") != nil {
		return errors.New(id + " 注册未确认，请检查服务管理器和受限日志，勿重复安装")
	}
	return nil
}
func (windowsPC) rotation(root string) error {
	sys, e := w.GetSystemDirectory()
	if e != nil {
		return errors.New("无法读取系统路径")
	}
	ps := filepath.Join(sys, "WindowsPowerShell/v1.0/powershell.exe")
	// Only the standard scheduled log job uses Windows PowerShell. No GUI or
	// deployment command runs a PowerShell script or changes execution policy.
	command := `"` + ps + `" -NoProfile -NonInteractive -File "` + filepath.Join(root, "ops/rotate-nginx-logs.ps1") + `" -Root "` + root + `"`
	tool := filepath.Join(sys, "schtasks.exe")
	if quietRun(tool, "/Create", "/TN", rotationTask, "/SC", "DAILY", "/ST", "03:20", "/RU", "SYSTEM", "/RL", "HIGHEST", "/TR", command) != nil || quietRun(tool, "/Query", "/TN", rotationTask) != nil {
		return errors.New("日志轮转任务未注册或冲突，未启动服务。请核对任务计划程序")
	}
	return nil
}
