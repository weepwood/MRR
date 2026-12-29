package main

import (
	"errors"
	"os"
	"path/filepath"
	"time"
)

const setupMarker = "manager-install.txt"

var setupSteps = []string{"准备目录", "注册后端", "注册网关", "配置日志轮转", "首次部署", "完成"}

func markSetup(root, phase string) error {
	d, e := protectedDir(root)
	if e != nil {
		return e
	}
	return storeRecord(d, setupMarker, phase)
}
func setupState(root string) string {
	d, e := protectedDir(root)
	if e != nil {
		return ""
	}
	v, e := readRegular(filepath.Join(d, setupMarker), 64)
	if os.IsNotExist(e) {
		return ""
	}
	for _, s := range setupSteps {
		if e == nil && s == v {
			return s
		}
	}
	return "记录异常"
}

type Incident struct {
	Time   string    `json:"time"`
	Level  string    `json:"level"`
	Title  string    `json:"title"`
	Advice string    `json:"advice"`
	Action string    `json:"action"`
	Route  string    `json:"route"`
	Items  []Finding `json:"items"`
}

func (l *Live) Incident(root string) (Incident, error) {
	if !l.busy.TryLock() {
		return Incident{}, errBusy
	}
	defer l.busy.Unlock()
	if !same(root, l.job.root) {
		return Incident{}, errors.New("请重新载入当前目录")
	}
	return l.job.incident(inspect(l.job.pc, l.job.root)), nil
}
func (t task) incident(s snapshot) Incident {
	i := Incident{Time: time.Now().Format("2006-01-02 15:04:05"), Level: "warn", Route: "diagnostics"}
	add := func(name, value, level string) {
		i.Items = append(i.Items, Finding{Name: name, Detail: value, Level: level})
	}
	status := func(ok bool) string {
		if ok {
			return "ok"
		}
		return "warn"
	}
	for _, pair := range []struct {
		label string
		svc   service
	}{{"入口网关", s.gate}, {"业务后端", s.back}} {
		owned := same(pair.svc.root, t.root)
		processOK := pair.svc.state == running && pair.svc.pid != 0 || pair.svc.state == stopped && pair.svc.pid == 0
		note := " · 归属未核实"
		if owned {
			note = " · 注册目录一致"
		}
		if !processOK {
			note += " · 服务进程待核实"
		}
		add(pair.label, pair.svc.state+note, status(owned && processOK && pair.svc.state == running))
	}
	phase := ""
	if t.pc.admin() {
		phase = setupState(t.root)
	}
	partial := phase != "" && phase != "完成"
	add("首装记录", or(phase, "未取得阶段记录"), status(!partial && phase != ""))
	add("当前版本", or(s.current.Version, "未核实")+" · 运行身份"+s.identity, status(s.linkError == "" && s.current.valid()))
	prev := "未保留上一版本"
	prevOK := true
	if p, e := currentPath(t.root, "previous"); e != nil {
		prev = "联接异常"
		prevOK = false
	} else if p != "" {
		if m, err := installedPrevious(p); err == nil {
			prev = "v" + m.Version
		} else {
			prev = "清单异常"
			prevOK = false
		}
	}
	add("上一版本", prev, status(prevOK))
	c := s.config
	add("配置与维护", map[bool]string{true: "关键项通过", false: "配置待核实"}[c.ready()]+" · 维护"+or(c.maintenance, "未知"), status(c.ready()))
	add("后端健康", s.health, status(s.health == "UP"))
	maintained := c.maintenance == "开启" && s.entry == "维护响应 503"
	add("入口响应", s.entry, status(maintained || c.maintenance == "关闭" && s.entry == "首页及探针可达"))
	gateOK, backOK := false, false
	if c.ready() && s.belongs() {
		if s.gate.state == stopped {
			gateOK = t.pc.idle(c.web)
			add("网关端口", portHint(gateOK), status(gateOK))
		}
		if s.back.state == stopped {
			backOK = t.pc.idle(c.app) && t.pc.idle(c.management)
			add("业务与管理端口", portHint(backOK), status(backOK))
		}
	}
	unresolved := false
	if t.pc.admin() && s.belongs() {
		if dir, err := protectedDir(t.root); err == nil {
			logs, err := readUpgrades(dir)
			if err != nil {
				unresolved = true
				add("升级记录", "无法核实", "warn")
			} else if len(logs) > 0 {
				r := logs[0]
				unresolved = r.Result == "running" || r.Result == "invalid" || r.Result == "failed" && r.Step >= 5
				label := map[string]string{"running": "未确认结束", "invalid": "记录异常", "failed": "失败", "cancelled": "已取消", "ok": "通过"}[r.Result]
				if r.Step > 0 {
					label = stepNames[r.Step-1] + " · " + label
				}
				add("最近升级", label, status(r.Result == "ok"))
			}
		} else {
			unresolved = true
		}
	}
	switch {
	case partial:
		i.Level = "fail"
		i.Title = "首装中断或未确认完成"
		i.Advice = "保留现有目录、配置和密钥。按首装阶段核实服务、计划任务与实际迁移，禁止重复首装。"
	case s.back.state == "未安装" && s.gate.state == "未安装" && freshTarget(t.root):
		i.Title = "尚未安装"
		i.Advice = "请先执行首装预检。"
	case !s.belongs() || !t.editAllowed():
		i.Title = "服务归属或权限待核实"
		i.Advice = "请核实管理员权限、注册目录与两项服务。缺少注册时保留现场，不重复安装。"
	case (s.back.state == running) != (s.back.pid != 0) || (s.gate.state == running) != (s.gate.pid != 0):
		i.Title = "服务进程与注册状态不一致"
		i.Level = "fail"
		i.Advice = "请核对服务进程和监听端口，不强制结束进程。"
	case unresolved || s.linkError != "" || !s.current.valid() || !prevOK:
		i.Title = "发布现场需要人工核对"
		i.Level = "fail"
		i.Route = "deploy"
		i.Advice = "对照升级阶段、版本联接和数据库迁移，保持维护。不要自动切回旧版本。"
	case !c.ready() || !safeLayout(t.root):
		i.Title = "配置或安装目录异常"
		i.Level = "fail"
		i.Advice = "核查受限文件、普通目录及配置来源。只恢复经确认的可编辑字段。"
		i.Route = "config"
	case s.gate.state == running && s.back.state == stopped && backOK && (maintained || c.maintenance == "关闭"):
		i.Title = "后端已停止，需保持入口维护"
		i.Action = backend
		i.Advice = "确认发布版本和数据库迁移已核实后，只启动后端。健康检查通过后仍会保留维护。"
	case s.back.state == running && s.gate.state == stopped && gateOK && s.health == "UP" && s.identity == "一致":
		i.Title = "网关已停止，后端运行正常"
		i.Action = gateway
		i.Advice = "将先开启维护，再单独启动网关并验证 503 响应。核实后请手动恢复访问。"
	case s.stopped():
		i.Title = "两项服务均已停止"
		i.Advice = "先确认停机是否在计划内，再从运维概览启动。"
		i.Route = "home"
	case s.running() && s.health == "UP" && s.identity == "一致" && (maintained || c.maintenance == "关闭" && s.entry == "首页及探针可达"):
		i.Title = "服务与入口一致"
		i.Advice = "无需修复。"
		i.Level = "ok"
		i.Route = "home"
		if maintained {
			i.Title = "维护中，等待验收"
			i.Advice = "业务、备份及迁移核实后在概览手动恢复访问。"
		}
	default:
		i.Title = "暂不具备自动处置条件"
		i.Level = "fail"
		i.Advice = "检查服务进程、端口、后端运行身份和维护响应。不要强杀进程或重跑安装。"
	}
	return i
}
func portHint(ok bool) string {
	if ok {
		return "空闲"
	}
	return "占用或无法核实"
}
func installedPrevious(p string) (manifest, error) {
	m, e := readManifest(p)
	if e != nil || filepath.Base(p) != m.dir() {
		return manifest{}, errors.New("旧版本无法确认")
	}
	return m, nil
}
func safeLayout(root string) bool {
	if !normalTree(root) {
		return false
	}
	for _, dir := range []string{"config", "config/nginx", "ops", "ops/services", "releases", "staging", "runtime", "runtime/nginx", "secrets"} {
		if !plainDir(filepath.Join(root, dir)) {
			return false
		}
	}
	return true
}

// Only one stopped, correctly registered service may be started. Never
// register, stop, replace a link or open the public gateway from this path.
func (l *Live) RecoverService(root, id string) (msg string, err error) {
	if !l.busy.TryLock() {
		return "", errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	if !same(t.root, root) || !t.editAllowed() || (id != gateway && id != backend) {
		return "", errors.New("恢复目标或权限未核实")
	}
	s := inspect(t.pc, root)
	before, e := readPair(root)
	if e != nil || t.incident(s).Action != id {
		return "", errors.New("当前不满足单项恢复条件，请重新检查")
	}
	if !t.confirm("单独启动 " + id + "\n目标    " + root + "\n当前版本    v" + s.current.Version + "\n\n请确认在获批维护窗口独占操作，已核实版本、配置、备份与迁移状态。后端启动可能执行迁移。不会更换发布版本或自动开放入口。确认继续？") {
		return "cancelled", nil
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return "", e
	}
	defer unlock()
	a, e := beginEvent(root, "单项恢复", "", nil)
	if e != nil {
		return "", e
	}
	defer a.finish(&err)
	if e = a.step("开启维护"); e != nil {
		return "", e
	}
	now := inspect(t.pc, root)
	pair, e := readPair(root)
	if e != nil || pair != before || !unchanged(s, now) || t.incident(now).Action != id {
		return "", errors.New("确认期间现场已变化，未启动服务")
	}
	if e = t.pc.reload(root, false); e != nil {
		return "", e
	}
	online := id == backend
	if e = t.maintenance(now.config, true, online); e != nil {
		return "", e
	}
	ready := inspect(t.pc, root)
	pair, e = readPair(root)
	if e != nil || pair != before || online && ready.entry != "维护响应 503" || ready.config.maintenance != "开启" || ready.back != s.back || ready.gate != s.gate || ready.current.Commit != s.current.Commit || ready.current.Version != s.current.Version || t.incident(ready).Action != id {
		return "", errors.New("启动前复查失败，保留维护")
	}
	target := s.back
	if id == gateway {
		target = s.gate
	}
	if e = a.step(map[bool]string{true: "启动后端", false: "启动网关"}[online]); e != nil {
		return "", e
	}
	t.log("仅启动 " + id + "，保留维护")
	if activePortRecord(root) && validatePortSet(root, now.current) != nil {
		return "", portDrift
	}
	if e = t.pc.control(root, id, target, true); e != nil {
		return "", e
	}
	if !until(t.wait, func() bool {
		return health(now.config.management) == "UP" && entry(now.config.web) == "维护响应 503"
	}) {
		return "", errors.New("未核实健康和维护响应，请保留现场")
	}
	final := inspect(t.pc, root)
	if !final.running() || !final.belongs() || final.current.Commit != s.current.Commit || final.current.Version != s.current.Version || final.health != "UP" || final.identity != "一致" || final.config.maintenance != "开启" || final.entry != "维护响应 503" || !final.config.ready() {
		return "", errors.New("恢复结果未通过复核，请检查并保持维护")
	}
	if online {
		if e = acknowledgeRestart(root, before); e != nil {
			return "", e
		}
	}
	return "单项恢复完成，入口仍在维护。请验收后手动恢复访问。", nil
}
