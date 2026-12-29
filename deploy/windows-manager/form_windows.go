package main

import (
	"fmt"
	"strings"
)

type editorState struct {
	fresh   bool
	session editSession
	section int
}

func labelID(i int) int { return fieldStart + 2*i }
func inputID(i int) int { return labelID(i) + 1 }
func (u *window) createEditor(normal, medium uintptr) {
	add(editorHeading, "STATIC", "", 0x280, medium)
	for i, name := range []string{"数据库与影像", "节点与运行参数", "存储与日志"} {
		add(sectionMain+i, "BUTTON", name, 0x11002, normal)
	}
	add(saveID, "BUTTON", saveConfig, 0x10000, medium)
	add(cancelID, "BUTTON", "取消", 0x10000, normal)
	for i, f := range formFields {
		add(labelID(i), "STATIC", f.title, 0x280, normal)
		style := uintptr(0x810080)
		if f.masked() {
			style |= 0x20
		}
		add(inputID(i), "EDIT", "", style, normal)
		send.Call(u.widgets[inputID(i)], 0xc5, 1024, 0)
	}
}
func (u *window) layoutEditor(x, area, height int) {
	// Main tabs are hidden while editing, leaving space for 4 rows at 768p.
	move(editorHeading, x, 94, area, 32)
	span := (area + 6) / 3
	for i := 0; i < 3; i++ {
		move(sectionMain+i, x+span*i, 132, span-6, 32)
	}
	y := 170
	step := min(76, max(50, (height-y-92)/4))
	w := (area - 16) / 2
	for i := range formFields {
		left := x + (i%2)*(w+16)
		top := y + (i%8)/2*step
		move(labelID(i), left, top, w, step-32)
		move(inputID(i), left, top+step-32, w, 30)
	}
	move(cancelID, x+area-260, height-87, 92, 34)
	move(saveID, x+area-158, height-87, 158, 34)
}
func (u *window) showEditor(on bool) {
	for i := editorHeading; i <= sectionStorage; i++ {
		show(i, on)
	}
	for i := tabHome; i <= tabLog; i++ {
		show(i, !on)
	}
	for i, f := range formFields {
		visible := on && i/8 == u.editor.section
		show(labelID(i), visible)
		show(inputID(i), visible)
		enabled(inputID(i), visible && (u.editor.fresh || f.key != javaKey))
	}
	if !on {
		return
	}
	for i := sectionMain; i <= sectionStorage; i++ {
		send.Call(u.widgets[i], 0xf1, num(i == sectionMain+u.editor.section), 0)
	}
	first := u.editor.section * 8
	if !u.editor.fresh && first == 0 {
		first++
	}
	call("SetFocus", u.widgets[inputID(first)])
}
func (u *window) beginEdit(fresh bool) {
	if u.busy || u.reading || !pc.admin() || !same(u.root, get(rootBox)) {
		return
	}
	ed := &editorState{fresh: fresh}
	if fresh {
		if u.zip.Hash == "" || !freshTarget(u.root) || !noServices(pc) {
			alert(u.hwnd, "无法全新安装", "请载入尚不存在的目录（父目录必须存在）并预检 ZIP。若已有服务，请使用版本部署。", 0x30)
			return
		}
	} else {
		session, e := (task{root: u.root, pc: pc}).openEditor()
		if e != nil {
			alert(u.hwnd, "配置无法编辑", e.Error(), 0x30)
			return
		}
		ed.session = session
	}
	u.openForm(ed)
}
func (u *window) openForm(ed *editorState) {
	u.editor = ed
	for _, id := range []int{adminID, infoID, rootBox, rootLoad} {
		enabled(id, false)
	}
	for id := stateID; id <= deployID; id++ {
		if id != noteID {
			show(id, false)
		}
	}
	show(editID, false)
	show(installID, false)
	heading := "编辑配置   /   只修改填写的项目，凭据不回显。"
	note := "留空沿用原值。先备份再保存，按维护流程重启后生效。"
	label := saveConfig
	if ed.fresh {
		label = firstInstall
		heading = "全新安装   /   v" + u.zip.Manifest.Version + "    ·    首组必填，其他页可按现场调整"
		note = "要求 JDK 21 和 PostgreSQL 16 专用空库。请核对所有影像节点，OSS 凭据可留空。"
	}
	set(saveID, label)
	set(editorHeading, heading)
	set(noteID, note)
	for i, f := range formFields {
		value := ""
		if ed.fresh {
			value = f.initial
			if f.key == javaKey {
				value = javaDefault()
			}
		} else if f.key == javaKey {
			value = "保留现有服务的 JDK"
		} else if !f.masked() {
			value = ed.session.visible[f.key]
		}
		set(inputID(i), value)
		send.Call(u.widgets[inputID(i)], 0xcd, 0, 0) // EM_EMPTYUNDOBUFFER
	}
	u.layout()
	u.showEditor(true)
}
func (u *window) leaveForm() {
	for i := range formFields {
		set(inputID(i), "")
		send.Call(u.widgets[inputID(i)], 0xcd, 0, 0)
	}
	u.editor = nil
	enabled(infoID, true)
	u.selectPage(u.page)
}
func (u *window) editorClick(id int) {
	ed := u.editor
	switch id {
	case sectionMain, sectionNodes, sectionStorage:
		ed.section = id - sectionMain
		u.showEditor(true)
	case cancelID:
		if question("取消编辑", "放弃本次输入并返回？") {
			u.leaveForm()
		}
	case saveID:
		input := values{}
		for i, f := range formFields {
			if !ed.fresh && f.key == javaKey {
				continue
			}
			val := get(inputID(i))
			if ed.fresh || val != "" && val != ed.session.visible[f.key] {
				input[f.key] = val
			}
		}
		base := ed.session.visible
		change, e := validateEdits(input, base, ed.fresh)
		if e != nil {
			alert(u.hwnd, "请核对配置", e.Error(), 0x30)
			return
		}
		var names []string
		for _, f := range formFields {
			if change.prod[f.key] != "" || change.secret[f.key] != "" {
				names = append(names, strings.Split(f.title, " · ")[0])
			}
		}
		action := saveConfig
		msg := "目录   " + u.root + "\n\n将更新 " + strings.Join(names, "、") + "。\n\n请确认目录可信、配置有备份且无并发写入。将额外创建受限备份，当前服务不会自动重启。"
		if ed.fresh {
			action = firstInstall
			msg = fmt.Sprintf("安装 v%s 到 %s\n数据库   %s\n\nZIP SHA-256\n%s\n\n请确认已从可信发布渠道逐字核对摘要，目标为独占空库，JDK 和安装目录可信，操作已获批准。将注册两项系统服务和日志任务，启动应用并执行数据库迁移。失败不自动回滚。", u.zip.Manifest.Version, u.root, input[jdbcKey], u.zip.Hash)
		}
		if !question(action, msg+"\n\n确认继续吗？") {
			return
		}
		u.leaveForm()
		u.runAction(action, ed.session, input)
	}
}
