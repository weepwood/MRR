package main

import (
	"context"
	"errors"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
	"syscall"
	"time"
	"unsafe"

	w "golang.org/x/sys/windows"
)

type windowsPC struct{}

func hideCommand(c *exec.Cmd) { c.SysProcAttr = &syscall.SysProcAttr{HideWindow: true} }

func ptr(s string) *uint16 { p, _ := w.UTF16PtrFromString(s); return p }
func (windowsPC) disk(root string) uint64 {
	var n uint64
	if w.GetDiskFreeSpaceEx(ptr(root), &n, nil, nil) != nil {
		return 0
	}
	return n
}
func (windowsPC) admin() bool { return w.GetCurrentProcessToken().IsElevated() }
func (windowsPC) lock() (func(), error) {
	h, e := w.CreateMutex(nil, false, ptr(`Global\MRR-Desktop-Manager-Operations-v1`))
	if e != nil {
		if h != 0 {
			w.CloseHandle(h)
		}
		return nil, errors.New("另一管理器正在操作或无法建立跨会话互斥锁")
	}
	return func() { w.CloseHandle(h) }, nil
}
func openSvc(name string, rights uint32) (w.Handle, error) {
	h, e := w.OpenSCManager(nil, nil, w.SC_MANAGER_CONNECT)
	if e != nil {
		return 0, e
	}
	defer w.CloseServiceHandle(h)
	return w.OpenService(h, ptr(name), w.SERVICE_QUERY_STATUS|w.SERVICE_QUERY_CONFIG|rights)
}
func localPath(p string) bool {
	return len(p) > 3 && filepath.IsAbs(p) && len(filepath.VolumeName(p)) == 2 && p[1] == ':' && !strings.ContainsAny(p[2:], ":*?\"<>|\r\n")
}
func svcRoot(h w.Handle, name string) string {
	var n uint32
	var buf [8192]uint64
	cfg := (*w.QUERY_SERVICE_CONFIG)(unsafe.Pointer(&buf[0]))
	if w.QueryServiceConfig(h, cfg, uint32(unsafe.Sizeof(buf)), &n) != nil || cfg.BinaryPathName == nil {
		return ""
	}
	raw := strings.TrimSpace(w.UTF16PtrToString(cfg.BinaryPathName))
	if strings.HasPrefix(raw, `"`) && strings.HasSuffix(raw, `"`) {
		raw = raw[1 : len(raw)-1]
	}
	if !localPath(raw) {
		return ""
	}
	r := filepath.Dir(filepath.Dir(filepath.Dir(raw)))
	if !same(raw, filepath.Join(r, "ops", "services", name+".exe")) {
		return ""
	}
	return r
}
func status(h w.Handle) (w.SERVICE_STATUS_PROCESS, error) {
	var st w.SERVICE_STATUS_PROCESS
	var n uint32
	e := w.QueryServiceStatusEx(h, w.SC_STATUS_PROCESS_INFO, (*byte)(unsafe.Pointer(&st)), uint32(unsafe.Sizeof(st)), &n)
	return st, e
}
func (windowsPC) service(name string) service {
	h, e := openSvc(name, 0)
	if e != nil {
		switch {
		case errors.Is(e, w.ERROR_SERVICE_DOES_NOT_EXIST):
			return service{state: "未安装"}
		case errors.Is(e, w.ERROR_ACCESS_DENIED):
			return service{state: "权限不足"}
		}
		return service{state: "查询失败"}
	}
	defer w.CloseServiceHandle(h)
	s, e := status(h)
	if e != nil {
		return service{state: "状态未知"}
	}
	text := map[uint32]string{w.SERVICE_RUNNING: running, w.SERVICE_STOPPED: stopped, w.SERVICE_START_PENDING: "正在启动", w.SERVICE_STOP_PENDING: "正在停止", w.SERVICE_PAUSED: "已暂停"}[s.CurrentState]
	return service{state: or(text, "状态未知"), pid: s.ProcessId, root: svcRoot(h, name)}
}

// Retain handles to the service wrapper and existing descendants. A PID alone can be reused.
func processTree(pid uint32, access uint32) ([]w.Handle, error) {
	if pid == 0 {
		return nil, errors.New("无法核实服务进程")
	}
	snap, e := w.CreateToolhelp32Snapshot(w.TH32CS_SNAPPROCESS, 0)
	if e != nil {
		return nil, errors.New("无法检查进程树")
	}
	defer w.CloseHandle(snap)
	kids := map[uint32][]uint32{}
	var p w.ProcessEntry32
	p.Size = uint32(unsafe.Sizeof(p))
	for e = w.Process32First(snap, &p); e == nil; e = w.Process32Next(snap, &p) {
		kids[p.ParentProcessID] = append(kids[p.ParentProcessID], p.ProcessID)
	}
	if !errors.Is(e, w.ERROR_NO_MORE_FILES) {
		return nil, errors.New("进程树读取不完整")
	}
	seen := map[uint32]bool{}
	queue := []uint32{pid}
	var handles []w.Handle
	for len(queue) > 0 {
		id := queue[0]
		queue = queue[1:]
		if seen[id] {
			continue
		}
		seen[id] = true
		h, e := w.OpenProcess(w.SYNCHRONIZE|access, false, id)
		if e != nil {
			closeAll(handles)
			return nil, errors.New("服务或子进程发生变化，无法确认退出条件")
		}
		handles = append(handles, h)
		queue = append(queue, kids[id]...)
	}
	return handles, nil
}
func closeAll(handles []w.Handle) {
	for _, h := range handles {
		w.CloseHandle(h)
	}
}
func ended(handles []w.Handle) bool {
	for _, h := range handles {
		v, e := w.WaitForSingleObject(h, 0)
		if e != nil || v != w.WAIT_OBJECT_0 {
			return false
		}
	}
	return true
}
func (pc windowsPC) control(root, name string, observed service, start bool) error {
	if !pc.admin() || !same(root, observed.root) || (name != backend && name != gateway) {
		return errors.New("权限或目标实例不匹配")
	}
	want, from, access := uint32(w.SERVICE_STOPPED), uint32(w.SERVICE_RUNNING), uint32(w.SERVICE_STOP)
	if start {
		want, from, access = from, want, w.SERVICE_START
	}
	h, e := openSvc(name, access)
	if e != nil {
		return errors.New(name + " 无法获得服务控制权限")
	}
	defer w.CloseServiceHandle(h)
	if !same(root, svcRoot(h, name)) {
		return errors.New("服务路径已变化")
	}
	st, e := status(h)
	if e != nil || st.CurrentState != from || st.ProcessId != observed.pid {
		return errors.New(name + " 状态已变，请刷新后复核")
	}
	var procs []w.Handle
	if start {
		e = w.StartService(h, 0, nil)
	} else {
		procs, e = processTree(st.ProcessId, 0)
		if e != nil {
			return e
		}
		defer closeAll(procs)
		var out w.SERVICE_STATUS
		e = w.ControlService(h, w.SERVICE_CONTROL_STOP, &out)
	}
	if e != nil {
		return errors.New(name + " 服务控制失败，未强制终止，请检查 Windows 服务管理器")
	}
	deadline := time.Now().Add(110 * time.Second)
	for time.Now().Before(deadline) {
		st, e = status(h)
		if e != nil {
			return errors.New(name + " 无法复核，请人工检查")
		}
		if st.CurrentState == want && ended(procs) {
			return nil
		}
		time.Sleep(450 * time.Millisecond)
	}
	return errors.New(name + " 等待服务或工作进程超时，未继续执行")
}
func (pc windowsPC) reload(root string, apply bool) error {
	if !pc.admin() || !same(root, pc.service(gateway).root) {
		return errors.New("拒绝控制非受管网关")
	}
	home := filepath.Join(root, "runtime", "nginx")
	for _, dir := range []string{root, filepath.Join(root, "runtime"), home, filepath.Join(root, "config"), filepath.Join(root, "config", "nginx")} {
		if !plainDir(dir) {
			return errors.New("Nginx 目录含重定向或不可用")
		}
	}
	exe := filepath.Join(home, "nginx.exe")
	file, e := os.Lstat(exe)
	if e != nil || !file.Mode().IsRegular() {
		return errors.New("缺少已安装的受管 Nginx")
	}
	args := []string{"-p", home, "-c", filepath.Join(root, nginxFile)}
	if apply {
		args = append(args, "-s", "reload")
	} else {
		args = append(args, "-t")
	}
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, exe, args...)
	cmd.Dir = home
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
	if cmd.Run() != nil {
		return errors.New("Nginx 校验或平滑重载失败，请检查受管网关配置")
	}
	return nil
}

func (windowsPC) idle(port string) bool { return idlePort(port) }
