//go:build desktop

package main

import (
	"embed"
	"errors"
	"fmt"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"time"
	"unsafe"

	"github.com/wailsapp/go-webview2/webviewloader"
	w "golang.org/x/sys/windows"
	"mrr.local/manager/internal/webview2"
)

// This is Microsoft's full x64 standalone installer, never its web bootstrapper.
//
//go:embed build/MicrosoftEdgeWebView2RuntimeInstallerX64.exe build/pg16.zip
var setupAssets embed.FS

const elevatedBoot = "--webview2-elevated"

func verifyTrust(path string) error {
	info := w.WinTrustFileInfo{FilePath: ptr(path)}
	info.Size = uint32(unsafe.Sizeof(info))
	data := w.WinTrustData{
		UIChoice: w.WTD_UI_NONE, UnionChoice: w.WTD_CHOICE_FILE,
		FileOrCatalogOrBlobOrSgnrOrCert: unsafe.Pointer(&info),
		StateAction:                     w.WTD_STATEACTION_VERIFY,
		ProvFlags:                       w.WTD_CACHE_ONLY_URL_RETRIEVAL,
	}
	data.Size = uint32(unsafe.Sizeof(data))
	err := w.WinVerifyTrustEx(w.InvalidHWND, &w.WINTRUST_ACTION_GENERIC_VERIFY_V2, &data)
	data.StateAction = w.WTD_STATEACTION_CLOSE
	_ = w.WinVerifyTrustEx(w.InvalidHWND, &w.WINTRUST_ACTION_GENERIC_VERIFY_V2, &data)
	runtime.KeepAlive(info)
	if err != nil {
		return fmt.Errorf("WebView2 离线签名验证失败。请由管理员检查时间、受信任的微软根证书与院内策略。%w", err)
	}
	return nil
}

func unpackInstaller(path string) error {
	source, e := setupAssets.Open("build/" + webview2.Name)
	if e != nil {
		return errors.New("未找到内嵌的 WebView2 安装程序")
	}
	defer source.Close()
	out, e := newPrivateFile(path)
	if e != nil {
		return errors.New("无法创建 WebView2 受保护安装文件")
	}
	n, copyErr := io.Copy(out, io.LimitReader(source, webview2.Size+1))
	if out.Close() != nil || copyErr != nil || n != webview2.Size {
		return errors.New("无法完整写入 WebView2 安装程序，请检查系统盘可用空间")
	}
	return nil
}

func withVerifiedInstaller(run func(string) (int, error)) (int, error) {
	// Use the system directory rather than an inherited user TEMP or working directory.
	winDir, e := w.GetWindowsDirectory()
	temp := filepath.Join(winDir, "Temp")
	if e != nil || !localPath(temp) || !normalTree(temp) {
		return 0, errors.New("Windows 临时目录不可用或包含重定向")
	}
	dir := filepath.Join(temp, "MRR-WebView2-"+randomText(16))
	if e = newPrivateDir(dir); e != nil {
		return 0, errors.New("无法创建仅限管理员和系统的安装目录")
	}
	defer os.Remove(dir)
	path := filepath.Join(dir, webview2.Name)
	defer os.Remove(path)
	if e = unpackInstaller(path); e != nil {
		return 0, e
	}
	// Deny replacement and writes from hash verification through process exit.
	h, e := w.CreateFile(ptr(path), w.GENERIC_READ, w.FILE_SHARE_READ, nil, w.OPEN_EXISTING, w.FILE_ATTRIBUTE_NORMAL, 0)
	if e != nil {
		return 0, errors.New("无法锁定 WebView2 安装文件")
	}
	locked := os.NewFile(uintptr(h), path)
	defer locked.Close()
	if e = webview2.Verify(locked); e != nil {
		return 0, e
	}
	if e = verifyTrust(path); e != nil {
		return 0, e
	}
	return run(path)
}

func runInstaller(path string) (int, error) {
	cmd := exec.Command(path, "/silent", "/install")
	cmd.Dir = filepath.Dir(path)
	hideCommand(cmd)
	if e := cmd.Run(); e != nil {
		if cmd.ProcessState != nil {
			return cmd.ProcessState.ExitCode(), nil
		}
		return 0, fmt.Errorf("无法启动受信任的 WebView2 安装程序，请检查系统策略。%w", e)
	}
	return 0, nil
}

func beforeWindow(smoke bool) bool {
	if smoke {
		file, err := setupAssets.Open("build/" + webview2.Name)
		if err != nil || webview2.Verify(file) != nil {
			os.Exit(24)
		}
		_ = file.Close()
	}
	pc := windowsPC{}
	b := bootOps{
		version: func() (string, error) { return webviewloader.GetAvailableCoreWebView2BrowserVersionString("") },
		admin:   pc.admin, lock: pc.lock, delay: time.Sleep, install: func() (int, error) { return withVerifiedInstaller(runInstaller) },
		elevate: func() error {
			exe, e := os.Executable()
			if e != nil || !localPath(exe) || w.ShellExecute(0, ptr("runas"), ptr(exe), ptr(elevatedBoot), nil, w.SW_SHOWNORMAL) != nil {
				return errors.New("WebView2 安装需要管理员权限。请将管理器解压到本机并允许系统提权")
			}
			return nil
		},
	}
	proceed, e := b.ensure(smoke, len(os.Args) == 2 && os.Args[1] == elevatedBoot)
	if e != nil {
		if !smoke {
			_, _ = w.MessageBox(0, ptr(e.Error()+"\n\nMRR 服务和配置未更改。"), ptr("MRR · WebView2 离线初始化"), w.MB_ICONERROR|w.MB_OK)
		}
		os.Exit(23)
	}
	return proceed
}

func init(){singlePayload=func()([]byte,error){return setupAssets.ReadFile("build/pg16.zip")}}
