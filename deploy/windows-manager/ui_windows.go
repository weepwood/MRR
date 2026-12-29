package main

import (
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"
	"unsafe"
)

const (
	titleID = 100 + iota
	adminID
	rootLabel
	rootBox
	rootLoad
	tabHome
	tabConfig
	tabDeploy
	tabLog
	stateID
	refreshID
	bodyBox
	noteID
	startID
	stopID
	restartID
	maintenanceID
	queryLabel
	queryBox
	clearID
	fileID
	deployID
	infoID
)

var actions = map[int]string{startID: start, stopID: stop, restartID: restart}
var pc windowsPC
var app = window{widgets: map[int]uintptr{}}

type window struct {
	instance, hwnd, bg, white      uintptr
	widgets                        map[int]uintptr
	dpi, page                      int
	created, failed, busy, reading bool
	root, progress, zipState       string
	snap                           snapshot
	zip                            candidate
	history                        []string
}

func discover() string {
	for _, id := range []string{backend, gateway} {
		if s := pc.service(id); s.root != "" && localPath(s.root) {
			return s.root
		}
	}
	exe, _ := os.Executable()
	d := filepath.Dir(exe)
	if strings.EqualFold(filepath.Base(d), "ops") {
		d = filepath.Dir(d)
	}
	if plainDir(filepath.Join(d, "ops", "services")) {
		return d
	}
	return `C:\MRR`
}
func (u *window) create() {
	u.root = discover()
	normal, big, medium := font(15, 400), font(22, 700), font(16, 600)
	static := func(id int, label string, f uintptr) { add(id, "STATIC", label, 0x280, f) }
	button := func(id int, label string) { add(id, "BUTTON", label, 0x10000, normal) }
	static(titleID, "MRR   /   部署管理中心", big)
	if pc.admin() {
		button(adminID, "已是管理员")
		enabled(adminID, false)
	} else {
		button(adminID, "以管理员身份打开")
	}
	static(rootLabel, "安装目录", normal)
	add(rootBox, "EDIT", u.root, 0x810080, normal)
	button(rootLoad, "载入目录")
	button(infoID, "帮助")
	for j, text := range []string{"部署概览", "配置清单", "版本部署", "操作记录"} {
		add(tabHome+j, "BUTTON", text, 0x11002, medium)
	}
	static(stateID, "正在读取本机状态…", medium)
	button(refreshID, "刷新状态")
	static(queryLabel, "搜索配置", normal)
	add(queryBox, "EDIT", "", 0x810080, normal)
	button(clearID, "清空搜索")
	for id := startID; id <= restartID; id++ {
		button(id, actions[id])
	}
	button(maintenanceID, pause)
	button(fileID, "选择 ZIP 并预检")
	button(deployID, "一键部署")
	add(bodyBox, "EDIT", "", 0xA10844, normal)
	static(noteID, "读取本机服务与配置…", normal)
	send.Call(app.widgets[bodyBox], 0xC5, 0x400000, 0)
}
func (u *window) layout() {
	var r rect
	user.NewProc("GetClientRect").Call(u.hwnd, uintptr(unsafe.Pointer(&r)))
	width, height := int(r.right)*96/u.dpi, int(r.bottom)*96/u.dpi
	x := 22
	if width < 850 {
		x = 12
	}
	area := width - 2*x
	move(titleID, x, 10, area-216, 37)
	move(adminID, width-x-206, 12, 146, 32)
	move(infoID, width-x-54, 12, 54, 32)
	move(rootLabel, x, 55, 76, 30)
	move(rootBox, x+78, 55, area-182, 30)
	move(rootLoad, width-x-96, 54, 96, 32)
	span := (area + 5) / 4
	for j := 0; j < 4; j++ {
		move(tabHome+j, x+j*span, 99, span-5, 38)
	}
	move(stateID, x, 146, area-114, 34)
	move(refreshID, width-x-102, 146, 102, 32)
	top := 190
	move(queryLabel, x, top, 76, 32)
	move(queryBox, x+78, top, area-189, 32)
	move(clearID, width-x-102, top, 102, 32)
	for j := 0; j < 4; j++ {
		move(startID+j, x+j*span, top, span-5, 34)
	}
	move(fileID, x, top, 190, 34)
	move(deployID, x+200, top, 140, 34)
	if u.page != tabLog {
		top += 46
	}
	move(bodyBox, x, top, area, height-top-52)
	move(noteID, x, height-45, area, 36)
}
func (u *window) selectPage(id int) {
	u.page = id
	for j := tabHome; j <= tabLog; j++ {
		send.Call(u.widgets[j], 0xf1, num(id == j), 0)
	}
	for j := startID; j <= maintenanceID; j++ {
		show(j, id == tabHome)
	}
	for j := queryLabel; j <= clearID; j++ {
		show(j, id == tabConfig)
	}
	for j := fileID; j <= deployID; j++ {
		show(j, id == tabDeploy)
	}
	u.layout()
	u.update()
}
func (u *window) record(line string) {
	u.history = append([]string{time.Now().Format("15:04:05") + "     " + line}, u.history...)
	if len(u.history) > 180 {
		u.history = u.history[:180]
	}
}
func (u *window) renderBody() {
	var result string
	switch u.page {
	case tabHome:
		if u.snap.updated.IsZero() {
			result = "正在读取服务与版本信息…"
		} else {
			result = u.snap.overview()
		}
	case tabConfig:
		c := u.snap.config
		result = fmt.Sprintf("只读文件值，敏感信息已隐藏。另有 %d 个未登记的键，原值不显示。\r\n\r\n", c.unknown) + c.text(get(queryBox))
	case tabLog:
		result = "本次会话  ·  仅显示管理器操作摘要，关闭后清除。\r\n\r\n" + strings.Join(u.history, "\r\n")
	case tabDeploy:
		if u.zip.Hash == "" {
			result = "部署 Windows 完整离线包\r\n\r\n1. 确认服务器已初始化，准备好 JDK 21、PostgreSQL 16、配置和备份。\r\n2. 选择官方 MRR-vX.Y.Z.zip，核对摘要、配置结构与迁移范围。\r\n3. 确认获批的维护窗口，核实后台任务已结束，再部署。\r\n\r\n仅安装应用版本，不覆盖配置、密钥、运行时或管理工具。" + "\r\n\r\n" + u.zipState
		} else {
			z := u.zip
			m := z.Manifest
			result = fmt.Sprintf("已通过文件预检     ·     %s     ·     %d 个文件     ·     %.1f MiB\r\n\r\n当前版本   %s     →     目标版本   v%s\r\n提交标识   %s\r\n配置结构   v%d     ·     迁移范围   %s 至 %s\r\n\r\nZIP 的 SHA-256  （请与可信发布渠道独立核对）\r\n%s\r\n\r\n%s\r\n不执行降级或自动回滚。包内摘要不证明来源。", filepath.Base(z.Path), z.Files, float64(z.Size)/(1<<20), or(u.snap.current.Version, "尚未部署"), m.Version, m.Commit, m.Config.Schema, m.Database.Min, m.Database.Max, z.Hash, u.zipState)
		}
	}
	if get(bodyBox) != result {
		set(bodyBox, result)
		send.Call(u.widgets[bodyBox], 0xb1, 0, 0)
	}
}
func (u *window) allowed(a string) bool {
	t := task{pc: pc, root: u.root, chosen: u.zip}
	return !u.busy && same(get(rootBox), u.root) && !u.snap.updated.IsZero() && t.ready(u.snap, a) == nil
}
func (u *window) update() {
	s := u.snap
	if !s.updated.IsZero() {
		set(stateID, s.summary())
	} else {
		set(stateID, "正在读取本机状态…")
	}
	change := pause
	if s.config.maintenance == "开启" {
		change = resume
	}
	actions[maintenanceID] = change
	set(maintenanceID, change)
	for id, a := range actions {
		enabled(id, u.allowed(a))
	}
	enabled(deployID, u.allowed(deploy))
	enabled(fileID, !u.busy && same(get(rootBox), u.root))
	enabled(refreshID, !u.busy && !u.reading)
	enabled(rootBox, !u.busy && !u.reading)
	enabled(rootLoad, !u.busy && !u.reading)
	enabled(adminID, !pc.admin() && !u.busy)
	for j := tabHome; j <= tabLog; j++ {
		enabled(j, !u.busy)
	}
	if u.busy {
		set(noteID, u.progress)
	} else if u.reading {
		set(noteID, "正在核实本机状态…")
	} else {
		note := "上次检查  " + s.updated.Format("15:04:05") + "    ·    关闭窗口不会停止服务。"
		if !pc.admin() {
			note = "只读模式   ·   查看受限配置状态和执行操作需要管理员权限。"
		}
		if u.page == tabDeploy && u.zip.Hash != "" {
			if err := (task{pc: pc, chosen: u.zip}).ready(s, deploy); err != nil {
				note = "部署不可用   ·   " + err.Error()
			}
		}
		if !same(get(rootBox), u.root) {
			note = "新目录尚未载入，当前仍显示原实例。请点击载入目录。"
		}
		set(noteID, note)
	}
	u.renderBody()
}
func (u *window) refresh(explicit bool) {
	if u.busy || u.reading || !same(get(rootBox), u.root) {
		return
	}
	u.reading = true
	root := u.root
	if explicit {
		u.update()
	} else {
		enabled(rootBox, false)
		enabled(rootLoad, false)
		enabled(refreshID, false)
	}
	go func() {
		snap := inspect(pc, root)
		dispatch(func() {
			u.reading = false
			if !u.busy && same(root, u.root) {
				u.snap = snap
				if explicit {
					u.record("刷新状态   ·   " + snap.summary())
				}
				u.update()
			}
		})
	}()
}
func (u *window) printProgress(line string) {
	dispatch(func() { u.progress = line; u.record(line); set(noteID, line) })
}
func (u *window) confirmDrain(line string) bool {
	confirmed := make(chan bool, 1)
	dispatch(func() { confirmed <- question("确认维护窗口与任务状态", line) })
	return <-confirmed
}
func (u *window) execute(action string) {
	if u.busy || !u.allowed(action) {
		return
	}
	msg := action + "\n目标目录    " + u.root +
		"\n\n仅允许在已授权且独占的运维窗口操作。请确认配置、服务归属与任务状态已核对，安装目录仅受信任管理员可写。"
	if action == deploy {
		msg += "\n\n目标版本 v" + u.zip.Manifest.Version + "\n" + u.zip.Hash +
			"\n\n请确认已核对可信来源、ZIP 摘要、备份及数据库迁移兼容性。部署可能执行不可逆迁移，失败不自动回滚。"
	}
	if action == stop {
		msg += "\n\n将关闭后端和网关，保留 PostgreSQL。"
	}
	if action == resume {
		msg += "\n\n将重新开放网关入口，请确认允许恢复访问。"
	}
	if !question("确认操作", msg+"\n\n继续吗？") {
		return
	}
	u.busy = true
	u.progress = action + "   ·   准备中"
	u.record(u.progress)
	u.update()
	t := task{pc: pc, root: u.root, chosen: u.zip, log: u.printProgress, confirm: u.confirmDrain, wait: 120 * time.Second}
	go func() {
		e := t.apply(action)
		snap := inspect(pc, t.root)
		dispatch(func() {
			u.busy = false
			u.snap = snap
			done := action + "完成"
			style := uintptr(0x40)
			if e != nil {
				done = action + "未完成   ·   " + e.Error()
				style = 0x30
			}
			u.record(done)
			if action == deploy {
				u.zip = candidate{}
				u.zipState = done
			}
			u.selectPage(tabHome)
			alert(u.hwnd, "MRR 部署管理中心", done+"\n\n当前检查    "+snap.summary()+"\n网关维护    "+snap.config.maintenance+"\n\n详见本次操作记录。", style)
		})
	}()
}
func checkZip(file string, log emit) (candidate, error) {
	dir, e := os.MkdirTemp("", "mrr-inspect-")
	if e != nil {
		return candidate{}, fmt.Errorf("无法创建本机临时目录")
	}
	defer os.RemoveAll(dir)
	return extractPackage(file, dir, "", log)
}
func (u *window) choose() {
	file := openZip(u.hwnd)
	if file == "" {
		return
	}
	if !localPath(file) {
		alert(u.hwnd, "请选择本地 ZIP", "先将完整包复制到本机磁盘。", 0x30)
		return
	}
	u.busy = true
	u.zip = candidate{}
	u.zipState = "预检中，尚未修改 MRR。"
	u.progress = u.zipState
	u.update()
	root := u.root
	go func() {
		z, e := checkZip(file, u.printProgress)
		s := inspect(pc, root)
		dispatch(func() {
			u.busy = false
			u.snap = s
			if e == nil {
				u.zip = z
				u.zipState = "仅完成文件检查，数据库实际迁移及备份仍需人工核对。"
				u.record("文件预检通过   ·   " + z.Manifest.dir())
			} else {
				u.zipState = "预检未通过   ·   " + e.Error()
				u.record(u.zipState)
			}
			u.update()
		})
	}()
}
func (u *window) click(id int) {
	if u.busy {
		return
	}
	if id >= tabHome && id <= tabLog {
		u.selectPage(id)
		return
	}
	if a, ok := actions[id]; ok {
		u.execute(a)
		return
	}
	switch id {
	case adminID:
		if adminOpen() {
			call("DestroyWindow", u.hwnd)
		} else {
			alert(u.hwnd, "仍为只读模式", "未获得管理员权限。", 0x40)
		}
	case infoID:
		alert(u.hwnd, "MRR 管理中心  "+version,
			"默认按 Windows 服务自动定位安装目录。未安装时默认 C:\\MRR。变更目录请点击“载入目录”。\n\n服务操作仅适用于标准 WinSW 和 Nginx 部署。数据库、在途任务和现场备份需单独核实。\n\n“暂停访问”仅控制网关维护。退出程序不会关闭 MRR。\n\n无法确认实例归属、运行身份或健康状态时，请使用原运维流程人工核查。", 0x40)
	case rootLoad:
		path := filepath.Clean(strings.TrimSpace(get(rootBox)))
		if !localPath(path) || !plainDir(path) {
			set(rootBox, u.root)
			alert(u.hwnd, "无法载入", "请填写本机现有的普通安装目录。", 0x30)
			return
		}
		u.snap = snapshot{}
		u.root = path
		set(rootBox, path)
		u.zip = candidate{}
		u.zipState = ""
		u.refresh(true)
	case refreshID:
		set(rootBox, u.root)
		u.refresh(true)
	case clearID:
		set(queryBox, "")
		call("SetFocus", u.widgets[queryBox])
	case fileID:
		u.choose()
	case deployID:
		u.execute(deploy)
	}
}
