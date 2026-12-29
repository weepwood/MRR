package main

import (
	"errors"
	"fmt"
	"strconv"
	"strings"
	"time"
)

// The compiled Vue entry targets Chrome 99. Reject development channels.
// An indeterminate loader result must never trigger a privileged install.
func compatibleEngine(version string) (bool, error) {
	if version == "" || strings.HasSuffix(version, " beta") || strings.HasSuffix(version, " dev") || strings.HasSuffix(version, " canary") {
		return false, nil
	}
	parts := strings.Split(version, ".")
	bad := errors.New("无法确认正式版 WebView2 的版本，请检查系统运行时")
	if len(parts) != 4 {
		return false, bad
	}
	var major uint64
	for i, p := range parts {
		v, err := strconv.ParseUint(p, 10, 32)
		if err != nil {
			return false, bad
		}
		if i == 0 {
			major = v
		}
	}
	return major >= 99, nil
}

type bootOps struct {
	version func() (string, error)
	admin   func() bool
	elevate func() error
	lock    func() (func(), error)
	install func() (int, error)
	delay   func(time.Duration)
}

func (b bootOps) available() (bool, error) {
	v, err := b.version()
	if err != nil {
		return false, errors.New("无法检测 WebView2，请检查系统运行时和本机策略")
	}
	return compatibleEngine(v)
}

// true means the current process may enter Wails. A successful handoff
// to the elevated process must exit the original process without a window.
func (b bootOps) ensure(smoke, relaunched bool) (bool, error) {
	ok, e := b.available()
	if e != nil || ok {
		return ok, e
	}
	if smoke {
		return false, errors.New("自检需要可用的 WebView2，不执行安装")
	}
	if !b.admin() {
		if relaunched {
			return false, errors.New("未获得管理员权限，无法安装 WebView2")
		}
		return false, b.elevate()
	}
	release, e := b.lock()
	if e != nil {
		return false, e
	}
	defer release()
	if ok, e = b.available(); e != nil || ok {
		return ok, e
	}
	code, e := b.install()
	if e != nil {
		return false, e
	}
	switch code {
	case 0:
	case 3010, 1641:
		return false, errors.New("WebView2 安装程序要求重启。请按院方维护流程重启服务器后重新打开管理器")
	default:
		return false, fmt.Errorf("WebView2 安装失败，返回码 0x%08X。请检查管理员权限、磁盘和系统安装策略", uint32(code))
	}
	for i := 0; i < 31; i++ {
		if i > 0 {
			b.delay(time.Second)
		}
		if ok, e = b.available(); e == nil && ok {
			return true, nil
		}
	}
	return false, errors.New("安装已返回成功，但仍未检测到可用的 WebView2。请检查运行时及重启要求后重新打开管理器")
}
