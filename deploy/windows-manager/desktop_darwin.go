//go:build desktop

package main

import (
	"embed"
	"github.com/wailsapp/wails/v2/pkg/options"
)

//go:embed web/mac
var site embed.FS

const assetDir = "web/mac"

func beforeWindow(bool) bool { return true }

func setupPlatform(app *options.App, d *Desktop, confirm func(string) bool) {
	d.simulate = simulateScan
	app.Title += " · 本地演练"
}
