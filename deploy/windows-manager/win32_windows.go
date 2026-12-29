package main

import (
	"os"
	"runtime"
	"strings"
	"syscall"
	"unicode/utf16"
	"unsafe"

	w "golang.org/x/sys/windows"
)

var (
	user       = w.NewLazySystemDLL("user32.dll")
	gdi        = w.NewLazySystemDLL("gdi32.dll")
	procDef    = user.NewProc("DefWindowProcW")
	send       = user.NewProc("SendMessageW")
	drawText   = user.NewProc("SetWindowTextW")
	msgBox     = user.NewProc("MessageBoxW")
	makeWindow = user.NewProc("CreateWindowExW")
	post       = user.NewProc("PostMessageW")
)

type winClass struct {
	size, style                   uint32
	proc                          uintptr
	classExtra, winExtra          int32
	instance, icon, cursor, brush uintptr
	menu, name                    *uint16
	smallIcon                     uintptr
}
type rect struct{ left, top, right, bottom int32 }
type message struct {
	window  uintptr
	id      uint32
	wp, lp  uintptr
	time    uint32
	x, y    int32
	private uint32
}
type openFile struct {
	size                           uint32
	owner, instance                uintptr
	filter, custom                 *uint16
	maxCustom, index               uint32
	file                           *uint16
	maxFile                        uint32
	titleFile                      *uint16
	maxTitle                       uint32
	dir, title                     *uint16
	flags                          uint32
	offset, extOffset              uint16
	defExt                         *uint16
	data, hook, template, reserved uintptr
	reservedDW, extra              uint32
}

func openZip(owner uintptr) string {
	names := utf16.Encode([]rune("MRR Windows 离线包 (*.zip)\x00*.zip\x00\x00"))
	var file [32768]uint16
	p := openFile{owner: owner, filter: &names[0], index: 1, file: &file[0], maxFile: uint32(len(file)), title: ptr("选择可信来源的 MRR Windows 完整 ZIP 包"), defExt: ptr("zip"), flags: 0x00080000 | 0x1000 | 0x800 | 0x8 | 0x4 | 0x10000000}
	p.size = uint32(unsafe.Sizeof(p))
	ok, _, _ := w.NewLazySystemDLL("comdlg32.dll").NewProc("GetOpenFileNameW").Call(uintptr(unsafe.Pointer(&p)))
	if ok == 0 {
		return ""
	}
	return w.UTF16ToString(file[:])
}
func alert(owner uintptr, title, text string, style uintptr) bool {
	v, _, _ := msgBox.Call(owner, uintptr(unsafe.Pointer(ptr(text))), uintptr(unsafe.Pointer(ptr(title))), style)
	return v == 6
}
func question(title, text string) bool { return alert(app.hwnd, title, text, 0x124) }
func adminOpen() bool {
	path, e := os.Executable()
	if e != nil {
		return false
	}
	v, _, _ := w.NewLazySystemDLL("shell32.dll").NewProc("ShellExecuteW").Call(app.hwnd, uintptr(unsafe.Pointer(ptr("runas"))), uintptr(unsafe.Pointer(ptr(path))), 0, 0, 1)
	return v > 32
}
func call(name string, params ...uintptr) uintptr {
	r, _, _ := user.NewProc(name).Call(params...)
	return r
}
func num(v bool) uintptr {
	if v {
		return 1
	}
	return 0
}
func scale(n int) uintptr     { return uintptr(n * app.dpi / 96) }
func set(id int, text string) { drawText.Call(app.widgets[id], uintptr(unsafe.Pointer(ptr(text)))) }
func get(id int) string {
	var raw [32768]uint16
	user.NewProc("GetWindowTextW").Call(app.widgets[id], uintptr(unsafe.Pointer(&raw[0])), uintptr(len(raw)))
	return w.UTF16ToString(raw[:])
}
func enabled(id int, b bool) { call("EnableWindow", app.widgets[id], num(b)) }
func show(id int, b bool)    { call("ShowWindow", app.widgets[id], num(b)*5) }
func add(id int, class, text string, style, font uintptr) {
	h, _, _ := makeWindow.Call(0, uintptr(unsafe.Pointer(ptr(class))), uintptr(unsafe.Pointer(ptr(text))), style|0x50000000,
		0, 0, 1, 1, app.hwnd, uintptr(id), app.instance, 0)
	if h == 0 {
		app.failed = true
		return
	}
	app.widgets[id] = h
	send.Call(h, 0x30, font, 0)
	if class == "EDIT" {
		send.Call(h, 0xd3, 3, scale(10)|(scale(10)<<16))
	}
}
func move(id, x, y, width, height int) {
	call("MoveWindow", app.widgets[id], scale(x), scale(y), scale(max(1, width)), scale(max(1, height)), 1)
}
func font(size, weight int) uintptr {
	f, _, _ := gdi.NewProc("CreateFontW").Call(uintptr(-int(scale(size))), 0, 0, 0, uintptr(weight), 0, 0, 0, 1, 0, 0, 5, 0, uintptr(unsafe.Pointer(ptr("Microsoft YaHei UI"))))
	if f == 0 {
		f, _, _ = gdi.NewProc("GetStockObject").Call(17)
	}
	return f
}

const asyncMsg = 0x8000 + 81

var callbacks = make(chan func(), 256)

func dispatch(fn func()) {
	callbacks <- fn
	post.Call(app.hwnd, asyncMsg, 0, 0)
}
func (ui *window) proc(hwnd uintptr, msg uint32, wp, lp uintptr) uintptr {
	switch msg {
	case 0x111: // WM_COMMAND
		id, notify := int(wp&0xffff), int(wp>>16)
		if ui.created && lp != 0 && ui.widgets[id] == lp {
			if notify == 0 {
				ui.click(id)
			}
			if id == rootBox && notify == 0x300 {
				ui.update()
			}
			if id == queryBox && notify == 0x300 && ui.page == tabConfig {
				ui.renderBody()
			}
		}
		return 0
	case asyncMsg:
		select {
		case fn := <-callbacks:
			fn()
		default:
		}
		return 0
	case 0x113:
		if wp == 77 && ui.editor == nil && ui.page == tabHome && ui.created && !ui.reading && !ui.busy {
			ui.refresh(false)
		}
		return 0
	case 5:
		if ui.created && wp != 1 {
			ui.layout()
		}
		return 0
	case 0x138: // WM_CTLCOLORSTATIC
		if ui.created {
			bg, color, brush := uintptr(0xFAF6F3), uintptr(0x544237), ui.bg
			switch lp {
			case ui.widgets[bodyBox]:
				bg, color, brush = 0xffffff, 0x38291b, ui.white
			case ui.widgets[titleID]:
				color = 0xba531c
			case ui.widgets[stateID]:
				color = 0x0c508c
				if strings.HasPrefix(ui.snap.summary(), "运行正常") {
					color = 0x577508
				}
			}
			gdi.NewProc("SetTextColor").Call(wp, color)
			gdi.NewProc("SetBkColor").Call(wp, bg)
			return brush
		}
	case 0x10:
		if ui.editor != nil && !question("关闭管理器", "放弃未保存的表单内容并退出？") {
			return 0
		}
		if ui.busy {
			alert(hwnd, "操作进行中", "为避免操作中断，请等待本次命令返回。", 0x40)
			return 0
		}
		call("DestroyWindow", hwnd)
		return 0
	case 2:
		call("PostQuitMessage", 0)
		return 0
	}
	r, _, _ := procDef.Call(hwnd, uintptr(msg), wp, lp)
	return r
}
func winMain(smoke bool) int {
	runtime.LockOSThread()
	defer runtime.UnlockOSThread()
	call("SetProcessDPIAware")
	ole := w.NewLazySystemDLL("ole32.dll")
	ole.NewProc("OleInitialize").Call(0)
	defer ole.NewProc("OleUninitialize").Call()
	var h w.Handle
	if w.GetModuleHandleEx(0, nil, &h) != nil {
		return 10
	}
	app.instance = uintptr(h)
	app.dpi = 96
	if f := user.NewProc("GetDpiForSystem"); f.Find() == nil {
		if d, _, _ := f.Call(); d > 0 {
			app.dpi = int(d)
		}
	}
	app.bg, _, _ = gdi.NewProc("CreateSolidBrush").Call(0xFAF6F3)
	app.white, _, _ = gdi.NewProc("CreateSolidBrush").Call(0xffffff)
	title := managerTitle()
	icon := call("LoadIconW", app.instance, 1)
	if icon == 0 {
		icon = call("LoadIconW", 0, 32512)
	}
	c := winClass{style: 3, proc: syscall.NewCallback(app.proc), instance: app.instance, icon: icon, smallIcon: icon, cursor: call("LoadCursorW", 0, 32512), brush: app.bg, name: ptr("MRR.NativeManager.Window.1")}
	c.size = uint32(unsafe.Sizeof(c))
	ok, _, _ := user.NewProc("RegisterClassExW").Call(uintptr(unsafe.Pointer(&c)))
	if ok == 0 {
		return 11
	}
	screenW, screenH := call("GetSystemMetrics", 0), call("GetSystemMetrics", 1)
	width, height := min(screenW*96/100, scale(1000)), min(screenH*90/100, scale(710))
	// Keep a stable window size on low-resolution server desktops. Allow maximize.
	app.hwnd, _, _ = makeWindow.Call(0x10000, uintptr(unsafe.Pointer(c.name)), uintptr(unsafe.Pointer(ptr(title))), 0x02cb0000, (screenW-width)/2, (screenH-height)/2, width, height, 0, 0, app.instance, 0)
	if app.hwnd == 0 {
		return 12
	}
	app.create()
	if app.failed {
		return 13
	}
	app.created = true
	app.layout()
	app.selectPage(tabHome)
	if smoke {
		for _, id := range []int{tabConfig, tabDeploy, tabLog, tabHome} {
			app.selectPage(id)
		}
		app.openForm(&editorState{fresh: true})
		for i, f := range formFields {
			if f.masked() {
				ch, _, _ := send.Call(app.widgets[inputID(i)], 0xd2, 0, 0)
				if ch == 0 || get(inputID(i)) != "" {
					return 15
				}
			}
		}
		app.editorClick(sectionNodes)
		app.editorClick(sectionStorage)
		app.leaveForm()
		app.openForm(&editorState{session: editSession{visible: values{dbUser: "account-fixture", dbPass: "never-display"}}})
		if get(inputID(2)) != "account-fixture" || get(inputID(3)) != "" {
			return 16
		}
		app.leaveForm()
		if len(app.widgets) < 60 || get(titleID) == "" || get(inputID(2)) != "" {
			return 14
		}
		call("DestroyWindow", app.hwnd)
		return 0
	}
	call("ShowWindow", app.hwnd, 5)
	call("UpdateWindow", app.hwnd)
	call("SetTimer", app.hwnd, 77, 12000, 0)
	app.refresh(true)
	var m message
	for {
		address := uintptr(unsafe.Pointer(&m))
		result, _, _ := user.NewProc("GetMessageW").Call(uintptr(unsafe.Pointer(&m)), 0, 0, 0)
		if int32(result) <= 0 {
			break
		}
		if call("IsDialogMessageW", app.hwnd, address) == 0 {
			call("TranslateMessage", address)
			call("DispatchMessageW", address)
		}
		runtime.KeepAlive(&m)
	}
	return 0
}
func main() {
	smoke := len(os.Args) == 2 && os.Args[1] == "--self-test"
	code := winMain(smoke)
	if code != 0 && !smoke {
		alert(0, "MRR 管理中心", "初始化失败。请在带桌面的 Windows x64 环境下运行。", 0x10)
	}
	os.Exit(code)
}
