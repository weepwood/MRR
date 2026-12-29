package main

import (
	"errors"
	"fmt"
	"maps"
	"os/user"
	"strings"
	"time"
)

func (l *Live) dutyAccess(root string) bool {
	return l != nil && l.job.pc.admin() && same(l.job.root, root) && l.local(root) && normalTree(root) && (l.job.mayReadHistory(root) || boundWatch(root))
}
func dutyActor() string {
	u, e := user.Current()
	if e != nil || !actorID.MatchString(u.Uid) {
		return ""
	}
	return u.Uid
}
func (l *Live) Watch(root string) (DutyView, error) {
	if !l.busy.TryLock() {
		return DutyView{}, errBusy
	}
	defer l.busy.Unlock()
	if !l.dutyAccess(root) {
		return DutyView{}, errDuty
	}
	dir, e := dutyDir(root, false)
	if e != nil {
		return DutyView{}, e
	}
	d, e := readDuty(dir)
	if e != nil {
		return DutyView{}, e
	}
	return d.view(dutyActor(), time.Now()), nil
}

func watchConsent(root string, r WatchRules) (map[string]string, string, error) {
	if r.Minutes != 5 && r.Minutes != 10 && r.Minutes != 15 {
		return nil, "", errDuty
	}
	p, e := readPair(root)
	if e != nil {
		return nil, "", e
	}
	approved, list := watchTargets(p, r)
	if r.Database && approved["db"] == "" {
		return nil, "", errors.New("只读数据库目标无效，请核对已保存配置")
	}
	if r.Images && approved["ba01"] == "" && approved["ba02"] == "" && approved["ba03"] == "" {
		return nil, "", errors.New("没有可核实的影像节点")
	}
	msg := fmt.Sprintf("实例    %s\n每 %d 分钟只读采集，超过两个周期视为过期。", root, r.Minutes)
	if r.Limits {
		msg += fmt.Sprintf("\n启用提醒：余量低于 15%%，可信备份超过 %d 小时，成功隔离演练超过 30 天。", r.backupHours())
	} else {
		msg += "\n容量与备份仅展示，不判断阈值。"
	}
	if list != "" {
		msg += "\n\n请核实并授权以下已保存目标。仅建立影像 TCP 连接，数据库仅用专用只读角色检查主库、版本、关键表和任务汇总。\n" + list
	} else {
		msg += "\n仅检查本机，不访问影像或数据库。"
	}
	return approved, msg, nil
}

func (l *Live) WatchAction(root, op, id string, rules WatchRules) (DutyView, error) {
	if !l.busy.TryLock() {
		return DutyView{}, errBusy
	}
	defer l.busy.Unlock()
	var empty DutyView
	who := dutyActor()
	if who == "" || !l.dutyAccess(root) {
		return empty, errDuty
	}
	t := l.job
	var grants map[string]string
	var msg string
	var e error
	var previous string
	switch op {
	case "takeover":
		id, previous, _ = strings.Cut(id, "|")
		if previous == who || !actorID.MatchString(previous) {
			return empty, errDuty
		}
		msg = "确认接手其他管理员的未结告警？\n原认领人   " + previous + "\n接班人   " + who + "\n双方身份将保留在本机。旧证据失效，须由你重新检查。"
	case "enable", "rules":
		if !t.editAllowed() {
			return empty, errDuty
		}
		grants, msg, e = watchConsent(root, rules)
		if e != nil {
			return empty, e
		}
		if op == "enable" {
			msg = "启用关窗值守\n将复制本管理器到 Program Files 下的受限目录，并注册两个可见的 SYSTEM 任务。仅向本机活动且已解锁的管理员会话显示通用提示。\n\n" + msg
		}
	case "disable":
		msg = "停用值守，仅移除经核实属于本实例的两个任务。保留本机记录，关窗后不再巡检和提醒。请安排人工值守。"
	case "resolve":
		msg = "请确认已核验该告警的实际恢复效果。不会修改配置验收状态或自动恢复访问。"
	case "mute":
		msg = "仅暂停对应影像节点的重复弹窗 30 分钟。仍会采集、记录，不会修改网关。"
	case "scan", "claim", "ack", "test", "unmute":
	default:
		return empty, errors.New("不支持的值守操作")
	}
	if msg != "" && !t.confirm(msg+"\n\n继续吗？") {
		return empty, errors.New("操作已取消")
	}
	if !l.dutyAccess(root) {
		return empty, errDuty
	}
	// Serialize the snapshot, not a human confirmation or notification dialog.
	release, e := dutyLock()
	if e != nil {
		return empty, e
	}
	defer release()
	dir, e := dutyDir(root, true)
	if e != nil {
		return empty, e
	}
	d, e := readDuty(dir)
	if e != nil {
		return empty, e
	}
	now := time.Now()
	if op == "takeover" {
		if a := d.alarm(id); a == nil || a.Owner != previous || a.Closed != "" {
			return empty, errors.New("交接对象已改变，请刷新后核实")
		}
	}
	switch op {
	case "enable", "rules":
		if op == "enable" && d.Enabled {
			return empty, errors.New("已启用，请刷新后调整设置")
		}
		if !t.editAllowed() {
			return empty, errDuty
		}
		current, _, err := watchConsent(root, rules)
		if err != nil || !maps.Equal(current, grants) {
			return empty, errors.New("授权目标已变更，请重新确认")
		}
		if op == "enable" {
			if e = installDuty(root); e != nil {
				return empty, e
			}
			d.Enabled = true
			d.Started = now.Format(time.DateTime)
			d.Heart = ""
			d.Sender = ""
			d.Test = "未测试"
			d.TestID = ""
			d.LastReminder = ""
		}
		d.Rules = rules
		d.Grants = current
		d.Consecutive = map[string]int{}
		for i := range d.Alarms {
			d.Alarms[i].Verified = ""
		}
		d.Probes = nil
		d.Last = ""
		d.event(now, who, map[string]string{"enable": "已启用后台值守", "rules": "已更新巡检授权和时效规则"}[op])
	case "disable":
		d.Enabled = false
		d.TestID = ""
		d.Test = "已停用"
		d.Silenced = ""
		d.Until = ""
		d.event(now, who, "停用后台值守，保留未结告警")
		if e = d.save(dir); e != nil {
			return empty, e
		}
		if e = removeDuty(root); e != nil {
			return empty, e
		}
		return d.view(who, now), nil
	case "scan":
		for i := range d.Alarms {
			a := &d.Alarms[i]
			if a.Owner == who && a.NeedsCheck && a.Closed == "" {
				a.NeedsCheck = false
			}
		}
		d.collect(t, false, now)
		d.clock(now)
		d.event(now, who, "手动复查业务依赖与容量")
	default:
		d.clock(now)
		if op == "resolve" {
			a := d.alarm(id)
			if a == nil || a.Owner != who || a.Closed != "" || a.Verified == "" || a.NeedsCheck || d.expired(now) || elapsed(now, a.Verified) > time.Duration(2*d.Rules.Minutes)*time.Minute {
				return empty, errors.New("复查结果不可用，请认领人重新检查")
			}
			if a.Code != "monitor" {
				d.collect(t, false, now)
				now = time.Now()
				a = d.alarm(id)
				if a.Verified == "" || d.expired(now) {
					d.event(now, who, "验收前复核未通过 · "+a.Name)
					if e = d.save(dir); e != nil {
						return empty, e
					}
					return empty, errors.New("状态已变化，验收前复核未通过，请关闭并刷新")
				}
			}
		}
		if e = d.update(op, id, who, now); e != nil {
			return empty, e
		}
	}
	if e = d.save(dir); e != nil {
		if op == "enable" {
			if err := removeDuty(root); err != nil {
				return empty, errors.Join(e, err)
			}
		}
		return empty, e
	}
	return d.view(who, time.Now()), nil
}

func (d *Desktop) DutyReport(root string) (Scan, error) {
	if d.smoke || !d.busy.TryLock() {
		return Scan{}, errBusy
	}
	defer d.busy.Unlock()
	d.report = Scan{}
	d.reportRoot = ""
	if !d.live.dutyAccess(root) {
		return Scan{}, errDuty
	}
	dir, e := dutyDir(root, false)
	if e != nil {
		return Scan{}, e
	}
	state, e := readDuty(dir)
	if e != nil {
		return Scan{}, e
	}
	d.report = state.summary(time.Now())
	d.reportRoot = root
	return d.report, nil
}
func (d *Desktop) DemoDutyReport(open, owned, checking int, enabled, stale bool) (Scan, error) {
	if d.smoke || !d.busy.TryLock() {
		return Scan{}, errBusy
	}
	defer d.busy.Unlock()
	if d.live != nil || open < 0 || open > 100 || owned < 0 || checking < 0 || owned+checking > open {
		return Scan{}, errDuty
	}
	state := "未启用"
	if enabled {
		state = "有效"
		if stale {
			state = "过期"
		}
	}
	d.report = Scan{ID: randomText(16), Demo: true, Text: fmt.Sprintf("MRR 值班交接摘要（演练）\r\n巡检心跳　%s\r\n待认领　%d\r\n已认领　%d\r\n待验收　%d\r\n请在本机核对各项证据。\r\n", state, open-owned-checking, owned, checking)}
	return d.report, nil
}

// Serialize target edits with consent and collection. Even a subsequent rollback
// must not silently reinstate an authorization the operator just invalidated.
func suspendWatchTargets(root string, before, after configPair) (func(), error) {
	all := WatchRules{Images: true, Database: true}
	prior, _ := watchTargets(before, all)
	next, _ := watchTargets(after, all)
	if prior["db"] != next["db"] {
		if e := revokeDaily(root); e != nil {
			return nil, e
		}
	}
	if maps.Equal(prior, next) {
		return func() {}, nil
	}
	unlock, err := dutyLock()
	if err != nil {
		return nil, err
	}
	success := false
	defer func() {
		if !success {
			unlock()
		}
	}()
	dir, err := dutyDir(root, false)
	if err != nil {
		return nil, err
	}
	state, err := readDuty(dir)
	if err != nil {
		return nil, err
	}
	changed := false
	for id, grant := range state.Grants {
		if prior[id] == grant && next[id] == grant {
			continue
		}
		delete(state.Grants, id)
		delete(state.Consecutive, id)
		changed = true
		for i := range state.Alarms {
			a := &state.Alarms[i]
			if a.Closed == "" && (a.Code == id || id == "db" && a.Code == "ocr") {
				a.Verified = ""
			}
		}
	}
	if changed {
		state.Probes = nil
		state.Last = ""
		state.event(time.Now(), dutyActor(), "目标变更，原巡检授权已撤销")
		if e := state.save(dir); e != nil {
			return nil, e
		}
	}
	success = true
	return unlock, nil
}
