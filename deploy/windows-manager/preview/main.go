package main

import (
	"context"
	"embed"
	"github.com/wailsapp/wails/v2"
	"github.com/wailsapp/wails/v2/pkg/options"
	"github.com/wailsapp/wails/v2/pkg/options/assetserver"
	"github.com/wailsapp/wails/v2/pkg/runtime"
	"io/fs"
)

//go:embed web
var site embed.FS

type Desktop struct{ ctx context.Context }

func (d *Desktop) PickZIP() Result {
	file, e := runtime.OpenFileDialog(d.ctx, runtime.OpenDialogOptions{Title: "选择 MRR Windows 完整离线包", Filters: []runtime.FileFilter{{DisplayName: "Windows 离线包", Pattern: "*.zip"}}})
	if e != nil {
		return Result{Error: "文件选择器不可用"}
	}
	if file == "" {
		return Result{Cancelled: true}
	}
	return inspectZIP(file, func(line string) { runtime.EventsEmit(d.ctx, "progress", line) })
}
func main() {
	desk := &Desktop{}
	view, _ := fs.Sub(site, "web")
	if err := wails.Run(&options.App{Title: "MRR 部署管理中心 · 本地演练", Width: 1152, Height: 792, MinWidth: 908, MinHeight: 634,
		AssetServer:      &assetserver.Options{Assets: view},
		BackgroundColour: &options.RGBA{R: 245, G: 247, B: 250, A: 255},
		OnStartup:        func(ctx context.Context) { desk.ctx = ctx },
		Bind:             []interface{}{desk},
	}); err != nil {
		panic("窗口初始化失败")
	}
}
