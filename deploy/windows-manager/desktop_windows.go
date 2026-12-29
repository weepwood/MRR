//go:build desktop

package main

import (
	"embed"
	"github.com/wailsapp/wails/v2/pkg/options"
	w "golang.org/x/sys/windows"
	"os"
	"path/filepath"
	"strings"
)

//go:embed web/windows
var site embed.FS

const assetDir = "web/windows"

func discover(pc machine) string {
	for _, id := range []string{backend, gateway} {
		if s := pc.service(id); s.root != "" && localPath(s.root) && normalTree(s.root) {
			return s.root
		}
	}
	exe, _ := os.Executable()
	dir := filepath.Dir(exe)
	if strings.EqualFold(filepath.Base(dir), "ops") {
		dir = filepath.Dir(dir)
	}
	if localPath(dir) && normalTree(filepath.Join(dir, "ops", "services")) {
		return dir
	}
	return `C:\MRR`
}

func setupPlatform(app *options.App, d *Desktop, confirm func(string) bool) {
	if d.smoke {
		return
	}
	pc := windowsPC{}
	d.localChecks = scanLocal
	d.validOutput = func(p string) bool {
		return localPath(p) && w.GetDriveType(ptr(p[:3])) == 3 && normalTree(filepath.Dir(p))
	}
	d.java = javaDefault()
	d.connect(pc, discover(pc), localPath, confirm, func() bool {
		path, err := os.Executable()
		return err == nil && w.ShellExecute(0, ptr("runas"), ptr(path), nil, nil, w.SW_SHOWNORMAL) == nil
	})
	if pf, err := w.KnownFolderPath(w.FOLDERID_ProgramFiles, 0); err == nil {
		d.live.job.pg = pgTools{bin: filepath.Join(pf, "PostgreSQL", "16", "bin")}
	}
	d.live.job.workload = readWorkload
	app.Bind = append(app.Bind, d.live)
}
