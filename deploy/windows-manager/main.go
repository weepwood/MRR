//go:build desktop && (darwin || windows)

package main

import (
	"context"
	"io/fs"
	"os"
	"sync/atomic"
	"time"

	"github.com/wailsapp/wails/v2"
	"github.com/wailsapp/wails/v2/pkg/options"
	"github.com/wailsapp/wails/v2/pkg/options/assetserver"
	win "github.com/wailsapp/wails/v2/pkg/options/windows"
	"github.com/wailsapp/wails/v2/pkg/runtime"
)

func main() {
	if dutyCLI() || planCLI() {
		return
	}
	d := &Desktop{smoke: len(os.Args) >= 2 && os.Args[1] == "--self-test"}
	if !beforeWindow(d.smoke) {
		return
	}
	var verified atomic.Bool
	if d.smoke {
		time.AfterFunc(24*time.Second, func() { os.Exit(22) })
	}
	view, e := fs.Sub(site, assetDir)
	if e != nil {
		os.Exit(11)
	}
	var ctx context.Context
	d.progress = func(line string) { runtime.EventsEmit(ctx, "progress", line) }
	d.ready = func() {
		if verified.CompareAndSwap(false, true) {
			go runtime.Quit(ctx)
		}
	}
	d.saveAs = func(name string) (string, error) {
		return runtime.SaveFileDialog(ctx, runtime.SaveDialogOptions{Title: "另存脱敏报告（请选择新文件名）", DefaultFilename: name,
			Filters: []runtime.FileFilter{{DisplayName: "文本报告", Pattern: "*.txt"}}})
	}
	d.choose = func() (string, error) {
		return runtime.OpenFileDialog(ctx, runtime.OpenDialogOptions{
			Title: "选择本机 MRR Windows 完整离线包", Filters: []runtime.FileFilter{{DisplayName: "Windows 离线包", Pattern: "*.zip"}}})
	}
	messages := win.DefaultMessages()
	messages.ContactAdmin = "WebView2 初始化异常，请检查本机运行时和策略后重试。"
	messages.Error = "MRR 部署管理中心"
	app := &options.App{Title: managerTitle(), Width: 1152, Height: 792, MinWidth: 908, MinHeight: 634,
		AssetServer: &assetserver.Options{Assets: view}, StartHidden: d.smoke,
		BackgroundColour: &options.RGBA{R: 245, G: 247, B: 250, A: 255},
		DragAndDrop:      &options.DragAndDrop{DisableWebViewDrop: true},
		Windows:          &win.Options{Messages: messages, DLLSearchPaths: win.DLLSearchSystem32},
		OnStartup:        func(c context.Context) { ctx = c },
		OnBeforeClose: func(c context.Context) bool {
			if !d.busy.TryLock() {
				return true
			}
			defer d.busy.Unlock()
			if d.draft.Load() {
				answer, e := runtime.MessageDialog(c, runtime.MessageDialogOptions{Type: runtime.QuestionDialog, Title: "未保存的配置", Message: "退出将丢弃当前草稿，确认退出吗？", DefaultButton: "No", CancelButton: "No"})
				return e != nil || answer != "Yes"
			}
			return false
		},
		Bind: []interface{}{d},
	}
	setupPlatform(app, d, func(msg string) bool {
		result, err := runtime.MessageDialog(ctx, runtime.MessageDialogOptions{Type: runtime.QuestionDialog, Title: "确认本机运维操作", Message: msg, DefaultButton: "No", CancelButton: "No"})
		return err == nil && result == "Yes"
	})
	if d.live != nil {
		d.live.pickArchive = func() (string, error) {
			return runtime.OpenFileDialog(ctx, runtime.OpenDialogOptions{Title: "选择受保护的 PostgreSQL 归档", Filters: []runtime.FileFilter{{DisplayName: "数据库自定义归档", Pattern: "*.dump"}}})
		}
	}
	if err := wails.Run(app); err != nil {
		os.Exit(20)
	}
	if d.smoke && !verified.Load() {
		os.Exit(21)
	}
}
