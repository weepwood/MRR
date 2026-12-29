package main

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"

	w "golang.org/x/sys/windows"
)

type planJob struct{ mode, name, home string }

func locatePlan(mode string, create bool) (planJob, error) {
	j := planJob{mode: mode}
	switch mode {
	case localMode:
		j.name = "MRR-Manager-LocalWAL"
	case vaultMode:
		j.name = "MRR-Manager-Vault"
	case dailyMode:
		j.name = "MRR-Manager-DailyBackup"
	case peerMode:
		j.name = "MRR-Manager-ClientWatch"
	default:
		return j, planErr
	}
	base, e := w.KnownFolderPath(w.FOLDERID_ProgramFiles, 0)
	if e != nil || !isWatchLocal(base) || !normalTree(base) {
		return j, planErr
	}
	j.home = filepath.Join(base, j.name)
	if _, e = os.Lstat(j.home); os.IsNotExist(e) {
		if !create {
			j.home = ""
			return j, nil
		}
		if newPrivateDir(j.home) != nil {
			return j, planErr
		}
	}
	if !normalTree(j.home) || !privatePath(j.home, true) {
		return j, planErr
	}
	return j, nil
}
func (j planJob) exe() string { return filepath.Join(j.home, dutyBinary) }
func (j planJob) lock() (func(), error) {
	h, e := w.CreateMutex(nil, false, ptr("Global\\"+j.name+"-v1"))
	if e != nil {
		if h != 0 {
			w.CloseHandle(h)
		}
		return nil, errors.New("计划正在执行或无法加锁，请稍后刷新")
	}
	return func() { w.CloseHandle(h) }, nil
}
func (j planJob) registered() bool {
	raw, e := scheduler("/Query", "/TN", j.name, "/XML")
	return e == nil && ownedAndEnabled(raw, j.exe(), j.mode) && privatePath(j.exe(), false)
}
func (j planJob) create(p *planState) error {
	if _, e := scheduler("/Query", "/TN", j.name, "/XML"); e == nil {
		return errors.New("同名计划任务已存在，请核实归属，未覆盖")
	}
	if putWatchBinary(j.home) != nil {
		return errors.New("无法复制并核实受限管理器，请检查空间和权限")
	}
	file := filepath.Join(j.home, "plan-"+randomText(8)+".xml")
	now := time.Now()
	doc := plannedXML(j.exe(), j.mode, now.Add(20*time.Second), false, "PT5M", "PT2M")
	if j.mode == dailyMode {
		doc = scheduledXML(j.exe(), j.mode, p.rule().next(now), true, "", "PT4H", p.Weekday)
	}
	if writeNew(file, string(doc)) != nil {
		return planErr
	}
	defer os.Remove(file)
	// The worker must find an enabled, matching record even if creation
	// raced another process. A task alone confers no authorization.
	if _, e := scheduler("/Create", "/TN", j.name, "/XML", file); e != nil {
		return errors.New("无法创建计划任务，请核实本机策略和同名任务")
	}
	if !j.registered() || p.save(j.home) != nil {
		if ownedJob(j.name, j.mode, j.exe()) {
			_, _ = scheduler("/Delete", "/TN", j.name, "/F")
		}
		return planErr
	}
	return nil
}
func (j planJob) remove(p *planState) error {
	p.Enabled = false
	if p.save(j.home) != nil {
		return planErr
	}
	if !ownedJob(j.name, j.mode, j.exe()) {
		return errors.New("已关闭执行授权。任务缺失或归属未核实，没有删除任务，请检查任务计划程序")
	}
	if _, e := scheduler("/Delete", "/TN", j.name, "/F"); e != nil {
		return errors.New("已关闭执行授权，请在任务计划程序核实残留任务")
	}
	return nil
}
func (l *Live) ReadPlan(mode, root string) (view PlanView, err error) {
	if !l.busy.TryLock() {
		return PlanView{}, errBusy
	}
	defer l.busy.Unlock()
	if mode == localMode || mode == vaultMode || !l.job.pc.admin() || mode == dailyMode && !same(root, l.job.root) {
		return PlanView{}, planErr
	}
	if mode == dailyMode && l.job.editAllowed() {
		defer func() {
			if err == nil {
				view.Capacity = l.job.backupSpace()
			}
		}()
	}
	j, e := locatePlan(mode, false)
	if e != nil || j.home == "" {
		return PlanView{}, e
	}
	p, e := readPlan(j.home, mode)
	if e != nil {
		return PlanView{}, e
	}
	if mode == dailyMode && p.Root != "" && !same(root, p.Root) {
		if p.Enabled {
			return PlanView{}, errors.New("备份任务属于其他安装目录，请载入原目录后核实")
		}
		return PlanView{}, nil
	}
	return p.view(time.Now(), !p.Enabled || j.registered()), nil
}
func (l *Live) ClientAccess(raw string) (ClientCheck, error) {
	if !l.busy.TryLock() {
		return ClientCheck{}, errBusy
	}
	defer l.busy.Unlock()
	if !l.job.pc.admin() {
		return ClientCheck{}, planErr
	}
	l.clientProof = clientTarget{}
	u, e := clientURL(raw)
	if e != nil {
		return ClientCheck{}, e
	}
	if !l.job.confirm("从这台电脑检查以下院内首页？\n" + u.String() + "\n\n仅读取首页、网关探针和首个启动脚本样本，不登录、不跟随跳转，不保存响应正文。") {
		return ClientCheck{}, errors.New("已取消检测")
	}
	target, e := resolveClient(u.String())
	if e != nil {
		r := newCheck(u.String())
		r.step(0, false, e.Error())
		return r, nil
	}
	r := checkClient(target)
	if r.OK {
		l.clientProof = target
		l.clientAt = time.Now()
	}
	return r, nil
}
func (l *Live) ChangePlan(mode, op, root, revision, input string) (PlanView, error) {
	var empty PlanView
	if !l.busy.TryLock() {
		return empty, errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	who := dutyActor()
	if mode == localMode || mode == vaultMode || !t.pc.admin() || who == "" || mode == dailyMode && (!same(root, t.root) || !isWatchLocal(root)) {
		return empty, planErr
	}
	j, e := locatePlan(mode, false)
	if e != nil {
		return empty, e
	}
	var db pgTarget
	var rule backupRule
	var target clientTarget
	var msg string
	switch op {
	case "enable":
		if mode == dailyMode {
			if rule, e = parseBackupRule(input); e != nil {
				return empty, e
			}
			if db, e = backupTarget(t); e != nil {
				return empty, e
			}
			msg = fmt.Sprintf("启用%s自动备份？\n实例  %s\n数据库  %s:%s/%s\n专用账号  mrr_ops_backup\n备份含业务数据，写入本机受限归档目录。请确认保管与磁盘空间。", rule.label(), t.root, db.host, db.port, db.db) + rule.consent()
		} else {
			target = l.clientProof
			if !target.approved(input, time.Since(l.clientAt)) {
				return empty, errors.New("请先对同一地址重新执行「立即检测」，通过后 5 分钟内启用")
			}
			msg = "启用异机提醒？\n" + target.address + "  →  " + target.ip + "\n每 5 分钟访问此内网首页、网关探针和启动脚本，连续三次失败提醒。更换地址或解析目标后须重新授权。"
		}
		msg += "\n\n将复制当前 EXE 到 Program Files 受限目录并注册可见 SYSTEM 任务 " + j.name + "。无需登录即可运行。"
	case "disable":
		msg = "停用 " + j.name + "？仅移除本机已核实任务，保留现有归档和记录。"
	case "ack":
		msg = "确认收到此故障提醒？将停止重复弹窗，继续检查，不会自动关闭故障。"
	case "accept":
		msg = "已从院内电脑核实实际登录和调阅恢复？将再检查网页，成功后结束本次故障。"
	case "test":
		if mode != peerMode {
			return empty, planErr
		}
		msg = "发送一次通用测试提醒到此电脑已解锁的管理员会话？"
	default:
		return empty, planErr
	}
	if !t.confirm(msg) {
		return empty, errors.New("操作已取消")
	}
	j, e = locatePlan(mode, op == "enable")
	if e != nil || j.home == "" {
		return empty, planErr
	}
	unlock, e := j.lock()
	if e != nil {
		return empty, e
	}
	defer unlock()
	p, e := readPlan(j.home, mode)
	if e != nil {
		return empty, e
	}
	if mode == dailyMode && !p.Enabled && !same(root, p.Root) {
		p = planState{}
	}
	if p.Revision != revision || mode == dailyMode && p.Enabled && !same(root, p.Root) {
		return empty, errors.New("计划已变化，请刷新后核对")
	}
	now := time.Now()
	if op == "enable" {
		if p.Enabled {
			return empty, planErr
		}
		next := planState{Mode: mode, PlanView: PlanView{Enabled: true, Started: now.Format(time.DateTime), Message: "已启用，等待首次执行", History: p.History}}
		if mode == dailyMode {
			release, err := t.pc.lock()
			if err != nil {
				return empty, err
			}
			defer release()
			current, err := backupTarget(t)
			if err != nil || db != current {
				return empty, targetErr
			}
			next.Clock, next.Weekday, next.Keep = rule.Clock, rule.Weekday, rule.Keep
			next.Root = t.root
			next.Grant = dbGrant(db)
			next.Day = p.Day
			next.record(now, who, "已授权"+rule.label()+"备份 · "+rule.retention())
		} else {
			report := checkClient(target)
			if !report.OK {
				return empty, errors.New("院内访问尚未通过，未启用。请先点「立即检测」核实原因")
			}
			l.clientProof = clientTarget{}
			next.Address = target.address
			next.IP = target.ip
			next.Sample = &report
			next.Success = report.Time
			next.record(now, who, "已授权异机提醒")
		}
		if e = j.create(&next); e != nil {
			return empty, e
		}
		return next.view(now, true), nil
	}
	if !p.Enabled {
		return empty, planErr
	}
	switch op {
	case "disable":
		p.record(now, who, "停用计划")
		if e = j.remove(&p); e != nil {
			return empty, e
		}
		return p.view(now, false), nil
	case "ack":
		e = p.acknowledge(who, now)
	case "accept":
		if mode != peerMode || p.Passes < 2 || elapsed(now, p.Last) > 10*time.Minute {
			return empty, planErr
		}
		r := checkClient(clientTarget{p.Address, p.IP})
		if !r.OK {
			p.observeClient(r, now)
		} else {
			e = p.accept(who, now)
		}
	case "test":
		if !j.registered() {
			return empty, planErr
		}
		p.record(now, who, "已请求测试提醒")
		p.Test = true
	}
	if e != nil {
		return empty, e
	}
	if e = p.save(j.home); e != nil {
		return empty, e
	}
	if op == "test" {
		if _, e = scheduler("/Run", "/TN", j.name); e != nil {
			return empty, errors.New("测试未启动，请检查任务计划程序")
		}
	}
	return p.view(now, j.registered()), nil
}
func revokeDaily(root string) error {
	j, e := locatePlan(dailyMode, false)
	if e != nil || j.home == "" {
		return e
	}
	unlock, e := j.lock()
	if e != nil {
		return e
	}
	defer unlock()
	p, e := readPlan(j.home, dailyMode)
	if e != nil || !p.Enabled || !same(root, p.Root) || p.Revoked {
		return e
	}
	p.Revoked = true
	p.record(time.Now(), dutyActor(), "数据库目标变更，暂停自动备份")
	return p.save(j.home)
}

func planCLI() bool {
	if len(os.Args) != 2 || os.Args[1] != dailyMode && os.Args[1] != peerMode && os.Args[1] != vaultMode && os.Args[1] != localMode {
		return false
	}
	token, e := w.GetCurrentProcessToken().GetTokenUser()
	if e != nil || !token.User.Sid.IsWellKnown(w.WinLocalSystemSid) {
		os.Exit(50)
	}
	j, e := locatePlan(os.Args[1], false)
	exe, ex := os.Executable()
	if e != nil || j.home == "" || ex != nil || !same(exe, j.exe()) || !privatePath(exe, false) {
		os.Exit(51)
	}
	if j.mode == vaultMode || j.mode == localMode {
		if j.runVault() != nil {
			os.Exit(53)
		}
		return true
	}
	if j.run() != nil {
		os.Exit(52)
	}
	return true
}
func (j planJob) run() error {
	unlock, e := j.lock()
	if e != nil {
		return e
	}
	defer unlock()
	p, e := readPlan(j.home, j.mode)
	if e != nil || !p.Enabled {
		return e
	}
	now := time.Now()
	if p.Test {
		p.Test = false
		if p.save(j.home) != nil {
			return planErr
		}
		who, yes := notifyDuty()
		note := "未确认测试提醒，请核对登录与锁屏状态"
		if yes {
			note = "测试提醒已收到"
		} else if who != "" {
			note = "测试已显示，未确认"
		}
		p.record(time.Now(), "SYSTEM", note)
		return p.save(j.home)
	}
	if j.mode == dailyMode {
		if !isWatchLocal(p.Root) || !normalTree(p.Root) {
			return planErr
		}
		t := task{root: p.Root, pc: windowsPC{}, log: func(string) {}}
		t.pg.bin = pgBin(filepath.Dir(j.home))
		e = p.daily(now, func() error { return p.save(j.home) }, func() error { return p.scheduledDump(t) })
	} else {
		if p.Last != "" && elapsed(now, p.Last) < 4*time.Minute {
			return nil
		}
		p.observeClient(checkClient(clientTarget{p.Address, p.IP}), now)
		if p.save(j.home) != nil {
			return planErr
		}
	}
	if p.shouldNotify(now) {
		who, ack := notifyDuty()
		if who != "" {
			p.Reminder = time.Now().Format(time.DateTime)
		}
		if ack {
			_ = p.acknowledge(who, time.Now())
		}
		if p.save(j.home) != nil {
			return planErr
		}
	}
	return e
}
