package main

import (
	"debug/pe"
	"os"
	"path/filepath"
	"strings"
)

type Result struct {
	Database  string `json:"database"`
	Error     string `json:"error"`
	Cancelled bool   `json:"cancelled"`
	Name      string `json:"name"`
	Version   string `json:"version"`
	Commit    string `json:"commit"`
	Hash      string `json:"hash"`
	Manager   string `json:"manager"`
	Files     int    `json:"files"`
	Schema    int    `json:"schema"`
	Size      int64  `json:"size"`
}
type Item struct {
	Key     string `json:"key"`
	Title   string `json:"title"`
	Group   string `json:"group"`
	Initial string `json:"initial"`
	Masked  bool   `json:"masked"`
	Page    int    `json:"page"`
}
type Schema struct {
	StartPorts  bool            `json:"startPorts"`
	StartSingle bool            `json:"startSingle"`
	StartVault  bool            `json:"startVault"`
	StartBackup bool            `json:"startBackup"`
	StartClient bool            `json:"startClient"`
	StartLogs   bool            `json:"startLogs"`
	StartConfig bool            `json:"startConfig"`
	Catalog     map[string]Help `json:"catalog"`
	Live        bool            `json:"live"`
	Smoke       bool            `json:"smoke"`
	Version     string          `json:"version"`
	Fields      []Item          `json:"fields"`
	Readonly    []Item          `json:"readonly"`
}

func (d *Desktop) Schema() Schema {
	out := Schema{StartSingle: d.live == nil && !d.smoke && len(os.Args) == 2 && os.Args[1] == "--single", StartVault: d.live == nil && !d.smoke && len(os.Args) == 2 && os.Args[1] == "--vault", StartBackup: d.live == nil && !d.smoke && len(os.Args) == 2 && os.Args[1] == "--backup", StartClient: d.live == nil && !d.smoke && len(os.Args) == 2 && os.Args[1] == "--client", StartLogs: d.live == nil && !d.smoke && len(os.Args) == 2 && os.Args[1] == "--logs", StartPorts: d.live == nil && !d.smoke && len(os.Args) == 2 && os.Args[1] == "--ports", StartConfig: d.live == nil && !d.smoke && len(os.Args) == 2 && os.Args[1] == "--configuration", Catalog: catalog, Live: d.live != nil, Smoke: d.smoke, Version: version}
	known := map[string]bool{}
	for n, f := range formFields {
		s := Item{Key: f.key, Title: f.title, Initial: f.initial, Masked: f.masked(), Page: n / 8}
		for _, item := range settings {
			if item.key == f.key {
				s.Group = item.group
			}
		}
		if f.key == javaKey {
			s.Group = "服务"
			s.Initial = `C:\Program Files\Java\jdk-21`
			if d.live != nil {
				s.Initial = d.java
			}
		}
		out.Fields = append(out.Fields, s)
		known[f.key] = true
	}
	for _, item := range settings {
		if !known[item.key] {
			out.Readonly = append(out.Readonly, Item{Key: item.key, Title: item.title, Group: item.group, Masked: item.private})
		}
	}
	return out
}

// Stateless validation only. No file read/write or service call is exposed.
func (d *Desktop) Check(input, base map[string]string, fresh bool) string {
	_, err := validateEdits(values(input), values(base), fresh)
	if err != nil {
		return err.Error()
	}
	return ""
}

func inspectZIP(path string, log emit, selected *candidate) Result {
	bad := func(msg string) Result { return Result{Error: msg} }
	info, e := os.Lstat(path)
	if e != nil || !info.Mode().IsRegular() || !strings.EqualFold(filepath.Ext(path), ".zip") {
		return bad("请选择本机的普通 ZIP 文件，不能是链接。")
	}
	tmp, e := os.MkdirTemp("", "mrr-readonly-")
	if e != nil {
		return bad("无法创建临时校验目录")
	}
	defer os.RemoveAll(tmp)
	c, e := extractPackage(path, tmp, "", log)
	if e != nil {
		return bad(e.Error())
	}
	if e = upgradeAllowed(c.Manifest, manifest{}); e != nil {
		return bad(e.Error())
	}
	if e = verifyRuntime(tmp); e != nil {
		return bad(e.Error())
	}
	mgr := "未包含管理器（旧版包）"
	exe := filepath.Join(tmp, "MRR-Manager.exe")
	if _, err := os.Stat(exe); err == nil {
		file, err := pe.Open(exe)
		if err != nil {
			return bad("包内管理器不是有效的 Windows 文件")
		}
		defer file.Close()
		header, ok := file.OptionalHeader.(*pe.OptionalHeader64)
		if !ok || file.Machine != pe.IMAGE_FILE_MACHINE_AMD64 || header.Subsystem != pe.IMAGE_SUBSYSTEM_WINDOWS_GUI || file.Section(".rsrc") == nil {
			return bad("管理器架构、资源或 GUI 类型不匹配")
		}
		mgr = "已包含 Windows x64 管理器"
	}
	if selected != nil {
		*selected = c
	}
	return Result{Database: c.Manifest.Database.Min + " – " + c.Manifest.Database.Max, Name: filepath.Base(path), Version: c.Manifest.Version, Commit: c.Manifest.Commit, Hash: c.Hash, Manager: mgr, Files: c.Files, Schema: c.Manifest.Config.Schema, Size: c.Size}
}
