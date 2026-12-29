package main

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const (
	start   = "启动 MRR"
	stop    = "停止 MRR"
	restart = "重启 MRR"
	pause   = "暂停访问"
	resume  = "恢复访问"
	deploy  = "部署版本"
)

type task struct {
	portGuard               func(manifest) error
	event                   *eventWriter
	category, restoreSource string
	pg                      pgTools
	workload                func(task) TaskCheck
	upgrade                 *journal
	pc                      machine
	root                    string
	chosen                  candidate
	log                     emit
	confirm                 func(string) bool
	wait                    time.Duration
}

func (t task) ready(s snapshot, action string) error {
	if !t.pc.admin() {
		return errors.New("当前只读，请以管理员身份重新打开")
	}
	if !s.belongs() {
		return errors.New("未核实两项服务及其注册目录，请先完成 WinSW 初始化")
	}
	for _, dir := range []string{".", "config", "config/nginx", "ops", "ops/services", "releases", "staging", "runtime", "runtime/nginx"} {
		if !plainDir(filepath.Join(s.root, dir)) {
			return fmt.Errorf("%s 缺失或不是普通安装目录", dir)
		}
	}
	if s.linkError != "" {
		return errors.New(s.linkError)
	}
	if !s.config.ready() {
		return errors.New("请先修正配置 · " + s.config.issues[0])
	}
	if s.current.Version == "" && action != deploy {
		return errors.New("尚未部署版本")
	}
	if s.running() && (s.current.Version == "" || s.health != "UP" || s.identity != "一致") {
		return errors.New("后端健康或运行版本未核实，拒绝自动操作")
	}
	if s.running() && ((s.config.maintenance == "开启" && s.entry != "维护响应 503") || (s.config.maintenance == "关闭" && s.entry != "首页及探针可达")) {
		return errors.New("入口和维护文件不一致，请先人工核查")
	}
	if t.portGuard == nil && activePortRecord(t.root) {
		if action == deploy || action == restart {
			return portPending
		}
		if action == start || action == resume {
			if s.config.maintenance != "开启" {
				return portPending
			}
			if action == resume && s.running() && !t.pc.portsOwned(s) {
				return errListenerOwner
			}
			if err := validatePortSet(t.root, s.current); err != nil {
				return err
			}
		}
	}
	switch action {
	case deploy:
		if s.current.Version != "" && pendingState(t.root) != "" {
			return errors.New("请先单独重启或启动并核实配置，再升级版本")
		}
		if s.current.Version != "" && reviewBlocked(t.root) {
			return errors.New("配置尚未验收或文件发生变化，请先核实配置")
		}
		if !s.stopped() && !s.running() {
			return errors.New("服务处于部分运行状态，不能切换版本")
		}
		if t.chosen.Path == "" || len(t.chosen.Hash) != 64 {
			return errors.New("请先预检 ZIP")
		}
		if err := upgradeAllowed(t.chosen.Manifest, s.current); err != nil {
			return err
		}
		if _, err := currentPath(s.root, "previous"); err != nil {
			return err
		}
		if _, e := os.Lstat(filepath.Join(s.root, "releases", t.chosen.Manifest.dir())); !errors.Is(e, os.ErrNotExist) {
			return errors.New("目标版本已存在或无法核对，不覆盖既有版本")
		}
		if s.disk < uint64(t.chosen.Size)+(512<<20) {
			return errors.New("无法核实磁盘容量或解压后可用空间不足 512 MiB")
		}
	case start:
		if !s.stopped() {
			return errors.New("需两个服务均停止方可启动")
		}
	case stop, restart, resume, pause:
		if !s.running() {
			return errors.New("仅在两个服务都运行时可执行该操作")
		}
		if action == resume && s.config.maintenance != "开启" {
			return errors.New("当前没有网关维护")
		}
		if action == pause && s.config.maintenance != "关闭" {
			return errors.New("已处于维护")
		}
	default:
		return errors.New("未知操作")
	}
	return nil
}
func atomicFile(path, content string) error {
	f, e := os.CreateTemp(filepath.Dir(path), ".mrr-*.tmp")
	if e != nil {
		return errors.New("无法准备维护文件")
	}
	defer os.Remove(f.Name())
	_, e = f.WriteString(content)
	if e == nil {
		e = f.Sync()
	}
	ce := f.Close()
	if e != nil || ce != nil || os.Rename(f.Name(), path) != nil {
		return errors.New("无法原子替换维护文件")
	}
	return nil
}
func until(budget time.Duration, check func() bool) bool {
	end := time.Now().Add(budget)
	for {
		if check() {
			return true
		}
		if time.Now().After(end) {
			return false
		}
		time.Sleep(750 * time.Millisecond)
	}
}
func (t task) maintenance(c configuration, on, online bool) error {
	file := filepath.Join(t.root, maintenanceFile)
	before, e := smallFile(file)
	if e != nil {
		return errors.New("无法读取维护状态")
	}
	active := "return 503;"
	inactive := "# maintenance disabled"
	if strings.TrimSpace(before) != active && strings.TrimSpace(before) != inactive {
		return errors.New("拒绝覆盖自定义维护规则")
	}
	body, expected := inactive, "首页及探针可达"
	if on {
		body, expected = active, "维护响应 503"
	}
	if strings.TrimSpace(before) == body && (!online || entry(c.web) == expected) {
		return nil
	}
	if e = atomicFile(file, body+"\r\n"); e != nil {
		return e
	}
	if !online {
		return nil
	}
	check := func() bool {
		return t.pc.reload(t.root, false) == nil && t.pc.reload(t.root, true) == nil && until(12*time.Second, func() bool { return entry(c.web) == expected })
	}
	if check() {
		return nil
	}
	// Restore the prior file if a maintenance change cannot be confirmed.
	if atomicFile(file, before) != nil || t.pc.reload(t.root, false) != nil || t.pc.reload(t.root, true) != nil {
		return errors.New("维护切换和恢复未能确认，请立即人工检查网关")
	}
	return errors.New("维护切换失败，已请求加载原配置，请核实实际入口")
}
func (t task) apply(action string) (err error) {
	if !t.pc.admin() {
		return errors.New("需以管理员身份运行")
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return e
	}
	defer unlock()
	if !t.editAllowed() {
		return errors.New("请核实服务归属及管理员权限")
	}
	a, e := beginEvent(t.root, action, "", nil)
	if e != nil {
		return e
	}
	t.event = a
	defer a.finish(&err)
	if action == pause {
		if e = a.step("开启维护"); e != nil {
			return e
		}
	}
	if action == resume {
		if e = a.step("恢复入口"); e != nil {
			return e
		}
	}
	if t.upgrade != nil {
		a.Reference = t.upgrade.ID
		return t.runUpgrade()
	}
	return t.applyLocked(action, "")
}
func (t task) applyLocked(action, staged string) error {
	var e error
	t.log("核实服务注册、安装路径和现场状态")
	s := inspect(t.pc, t.root)
	if e = t.ready(s, action); e != nil {
		return e
	}
	if e = t.verifyContext(s.current); e != nil {
		return e
	}
	if e = t.pc.reload(t.root, false); e != nil {
		return e
	}
	c := s.config
	manual := c.maintenance == "开启" || t.upgrade != nil || t.portGuard != nil
	if action == pause {
		return t.maintenance(c, true, true)
	}
	if action == resume {
		if s.identity != "一致" || s.health != "UP" {
			return errors.New("健康或版本不一致，保持维护")
		}
		if e = t.maintenance(c, false, true); e != nil {
			return e
		}
		if activePortRecord(t.root) {
			return clearPortRecord(t.root)
		}
		return nil
	}
	if e = t.phase(2); e != nil {
		return e
	}
	stage := staged
	m := s.current
	if stage != "" {
		m = t.chosen.Manifest
	} else if action == deploy {
		stage, e = os.MkdirTemp(filepath.Join(t.root, "staging"), "go-manager-")
		if e != nil {
			return errors.New("无法建立独立暂存目录")
		}
		defer os.RemoveAll(stage)
		checked, e := extractPackage(t.chosen.Path, stage, t.chosen.Hash, t.log)
		if e != nil {
			return e
		}
		if !sameCandidate(t.chosen, checked) {
			return errors.New("预检后发布包发生变化")
		}
		m = checked.Manifest
		now := inspect(t.pc, t.root)
		if !unchanged(s, now) {
			return errors.New("解压时现场状态已变化，未进入维护")
		}
	}
	if e = t.phase(3); e != nil {
		return e
	}
	if t.upgrade != nil {
		now := inspect(t.pc, t.root)
		if !unchanged(s, now) || t.verifyContext(now.current) != nil {
			return errors.New("解压后现场已变化，未进入维护")
		}
	}
	if s.running() {
		if e = t.drainCheck(action, s, false); e != nil {
			return e
		}
		if !unchanged(s, inspect(t.pc, t.root)) {
			return errors.New("核对任务期间状态已变化，未进入维护")
		}
		t.log("阻断新业务请求并验证网关维护响应")
		if e = t.maintenance(c, true, true); e != nil {
			return e
		}
		if e = t.phase(4); e != nil {
			return e
		}
		if !t.confirm("已核实网关维护响应。请核实在途请求、导出、迁移、OCR 和其他写入均已结束，计划任务和其他管理工具不会同时操作。" +
			"\n\n只有确认独占后才可停止原服务。选择“否”将保留维护状态，不停止服务。") {
			return errDrainCancelled
		}
		before := inspect(t.pc, t.root)
		if t.verifyContext(before.current) != nil || before.config.maintenance != "开启" || before.entry != "维护响应 503" || before.health != "UP" || before.identity != "一致" || before.current.Commit != s.current.Commit || before.back != s.back || before.gate != s.gate || !before.config.ready() {
			return errors.New("维护期间状态已变化，拒绝停止服务")
		}
		if e = t.drainCheck(action, before, true); e != nil {
			return fmt.Errorf("%w 已保留维护。", e)
		}
		final := inspect(t.pc, t.root)
		if !unchanged(before, final) || t.verifyContext(final.current) != nil || !t.pc.admin() {
			return errors.New("停机前最后核对失败，保留维护")
		}
		if t.portGuard != nil && !t.pc.portsOwned(final) {
			return errListenerOwner
		}
		t.log("等待 MRR-Backend 和原工作进程退出")
		if e = t.pc.control(t.root, backend, s.back, false); e != nil {
			return e
		}
		if action == stop {
			t.log("等待 MRR-Gateway 和网关进程退出")
			if e = t.pc.control(t.root, gateway, s.gate, false); e != nil {
				return e
			}
		}
	} else {
		if e = t.maintenance(c, true, false); e != nil {
			return e
		}
		if e = t.phase(4); e != nil {
			return e
		}
	}
	b, g := t.pc.service(backend), t.pc.service(gateway)
	if b.state != stopped || !same(t.root, b.root) || !same(t.root, g.root) || !t.pc.idle(c.app) || !t.pc.idle(c.management) {
		return errors.New("未核实后端退出或端口仍占用，拒绝继续")
	}
	if action == stop {
		if g.state != stopped || !t.pc.idle(c.web) {
			return errors.New("网关未确认停止或入口端口仍被占用")
		}
		if !manual {
			return t.maintenance(c, false, false)
		}
		return nil
	}
	if g != s.gate || (g.state == stopped && !t.pc.idle(c.web)) {
		return errors.New("网关状态已变化或端口正被使用")
	}
	old, e := installed(t.root)
	if e != nil || old.Commit != s.current.Commit || old.Version != s.current.Version {
		return errors.New("原版本已变化，未切换")
	}
	if action == deploy {
		if e = t.verifyContext(old); e != nil {
			return e
		}
		if e = t.phase(5); e != nil {
			return e
		}
		t.log("保留旧版本并切换 current 目录")
		target := filepath.Join(t.root, "releases", m.dir())
		if _, e := os.Lstat(target); !errors.Is(e, os.ErrNotExist) || os.Rename(stage, target) != nil {
			return errors.New("无法落地发布目录，拒绝覆盖已有版本")
		}
		if old.Version != "" {
			last, e := currentPath(t.root, "current")
			if e != nil || last == "" {
				return errors.New("旧目录丢失")
			}
			if e = changeLink(t.root, "previous", last); e != nil {
				return e
			}
		}
		if e = changeLink(t.root, "current", target); e != nil {
			return e
		}
	}
	if e = t.phase(6); e != nil {
		return e
	}
	loaded, loadErr := readPair(t.root)
	if t.upgrade != nil && (loadErr != nil || loaded != t.upgrade.original) {
		return errors.New("配置发生变化，保留维护，请核对后再启动")
	}
	if t.portGuard != nil {
		if e = t.portGuard(m); e != nil {
			return e
		}
	}
	t.log("启动唯一后端并核对健康、版本和 Git 提交")
	if e = t.pc.control(t.root, backend, b, true); e != nil {
		return e
	}
	if !until(t.wait, func() bool { return health(c.management) == "UP" }) {
		return errors.New("后端健康检查超时，保留维护，不自动回滚")
	}
	if identity(c.management, m) != "一致" {
		return errors.New("运行版本或提交不匹配，保留维护")
	}
	if e = t.phase(7); e != nil {
		return e
	}
	if g.state == stopped {
		t.log("启动 MRR-Gateway 并验证入口")
		if e = t.pc.control(t.root, gateway, g, true); e != nil {
			return e
		}
	}
	if !until(12*time.Second, func() bool { return entry(c.web) == "维护响应 503" }) {
		return errors.New("网关维护响应未核实，请立即检查实际入口")
	}
	if !manual {
		t.log("按原维护意图恢复入口")
		if e = t.maintenance(c, false, true); e != nil {
			return e
		}
	}
	after := inspect(t.pc, t.root)
	if !after.running() || !after.belongs() || after.health != "UP" || after.identity != "一致" || after.current.Commit != m.Commit || after.config.maintenance != map[bool]string{true: "开启", false: "关闭"}[manual] || (!manual && after.entry != "首页及探针可达") || (manual && after.entry != "维护响应 503") {
		if !manual && after.gate.state == running && after.belongs() {
			_ = t.maintenance(c, true, true)
		}
		return errors.New("最终检查失败，请人工核实网关维护和业务状态")
	}
	if staged == "" && loadErr == nil {
		if e = acknowledgeRestart(t.root, loaded); e != nil {
			return e
		}
	}
	return nil
}
func unchanged(a, b snapshot) bool {
	return a.back == b.back && a.gate == b.gate && a.current.Commit == b.current.Commit && a.current.Version == b.current.Version && a.health == b.health && a.identity == b.identity && a.entry == b.entry && a.config.maintenance == b.config.maintenance && a.config.app == b.config.app && a.config.management == b.config.management && a.config.web == b.config.web && b.config.ready() && b.linkError == ""
}
func sameCandidate(a, b candidate) bool {
	return a.Hash == b.Hash && a.Manifest.Version == b.Manifest.Version && a.Manifest.Commit == b.Manifest.Commit && a.Size == b.Size
}
