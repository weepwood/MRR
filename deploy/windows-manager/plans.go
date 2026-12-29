package main

import (
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"
)

const dailyMode = "--backup-daily"
const peerMode = "--client-watch"
const scheduledBackup = "定时备份数据库"
const planFile = "plan.json"

var planErr = errors.New("计划状态或任务归属无法核实，请检查本机管理员权限与任务计划程序")
var targetErr = errors.New("请核实已安装实例、配置验收、PostgreSQL 16 工具及专用备份账号的精确授权")

type PlanView struct {
	Weekday  int             `json:"weekday"`
	Keep     int             `json:"keep"`
	Cleanup  string          `json:"cleanup"`
	Removed  int             `json:"removed"`
	Capacity *backupCapacity `json:"capacity,omitempty"`
	Enabled  bool            `json:"enabled"`
	Revision string          `json:"revision"`
	Clock    string          `json:"clock"`
	Address  string          `json:"address"`
	Started  string          `json:"started"`
	Last     string          `json:"last"`
	Success  string          `json:"success"`
	Next     string          `json:"next"`
	Message  string          `json:"message"`
	Status   string          `json:"status"`
	Warning  string          `json:"warning"`
	Failures int             `json:"failures"`
	Passes   int             `json:"passes"`
	Alarm    bool            `json:"alarm"`
	Ack      string          `json:"ack"`
	Sample   *ClientCheck    `json:"sample"`
	History  []PlanEvent     `json:"history"`
}
type PlanEvent struct {
	Time  string `json:"time"`
	Note  string `json:"note"`
	Actor string `json:"actor"`
}
type planState struct {
	PlanView
	Mode, Root, Grant, IP, Day, Reminder string
	Test                                 bool
	Revoked                              bool
}

func (p *planState) record(now time.Time, actor, note string) {
	p.History = append([]PlanEvent{{now.Format(time.DateTime), note, actor}}, p.History...)
}
func planClock(s string) bool {
	t, e := time.Parse("15:04", s)
	return e == nil && t.Format("15:04") == s
}
func appointment(now time.Time, clock string) time.Time {
	at, _ := time.ParseInLocation("15:04", clock, now.Location())
	return time.Date(now.Year(), now.Month(), now.Day(), at.Hour(), at.Minute(), 0, 0, now.Location())
}
func nextDaily(now time.Time, clock string) time.Time {
	at := appointment(now, clock)
	if !at.After(now) {
		at = at.AddDate(0, 0, 1)
	}
	return at
}
func readPlan(home, mode string) (planState, error) {
	var p planState
	path := filepath.Join(home, planFile)
	raw, e := readRegular(path, 128<<10)
	if os.IsNotExist(e) {
		return p, nil
	}
	if e != nil || !privatePath(path, false) || json.Unmarshal([]byte(raw), &p) != nil || p.Mode != mode || recordTime(p.Revision) == "" || !validStamp(p.Last) || !validStamp(p.Reminder) || p.Started == "" || !validStamp(p.Started) {
		return planState{}, planErr
	}
	if mode == dailyMode && (!p.rule().valid() || p.Root == "" || !validHash(p.Grant)) {
		return planState{}, planErr
	}
	if mode == peerMode {
		u, e := clientURL(p.Address)
		if e != nil || u.String() != p.Address || p.IP == "" {
			return planState{}, planErr
		}
	}
	return p, nil
}
func (p *planState) save(home string) error {
	if !privatePath(home, true) {
		return planErr
	}
	// Keep older events in the same admin-only directory. The UI shows
	// the latest 16, but trimming that list must never discard history.
	if len(p.History) > 16 {
		old, err := json.Marshal(p.History[16:])
		if err != nil || storeRecord(home, "history-"+newID()+".json", string(old)) != nil {
			return planErr
		}
		p.History = p.History[:16]
	}
	p.Revision = newID()
	b, e := json.Marshal(p)
	if e != nil || len(b) > 128<<10 || storeRecord(home, planFile, string(b)) != nil {
		return planErr
	}
	return nil
}
func (p planState) view(now time.Time, registered bool) PlanView {
	v := p.PlanView
	if !v.Enabled {
		return v
	}
	if !registered {
		v.Warning = "未核实计划任务，请检查是否缺失、禁用或被替换"
	}
	if p.Mode == dailyMode {
		v.Next = p.rule().next(now).Format(time.DateTime)
		if p.Cleanup != "" {
			v.Warning = p.Cleanup
		}
		due := p.rule().previous(now)
		if p.Revoked {
			v.Warning = "数据库目标已变更，请停用并重新授权"
		}
		if due.Format(time.DateTime) > p.Started && p.Day < due.Format(time.DateOnly) && now.Sub(due) > 15*time.Minute {
			v.Warning = "已过计划时间，未见本次备份记录，请核查任务并手动补备份"
		}
		if v.Status == "running" && elapsed(now, p.Last) > 4*time.Hour {
			v.Warning = "上次备份未正常结束，请检查剩余空间和归档"
		}
	} else if elapsed(now, or(p.Last, p.Started)) > 10*time.Minute {
		v.Warning = "两轮未取得新结果，请检查观察电脑和计划任务"
	}
	return v
}
func (p *planState) observeClient(r ClientCheck, now time.Time) {
	if elapsed(now, p.Last) > 10*time.Minute {
		p.Passes, p.Failures = 0, 0
	}
	p.Last = now.Format(time.DateTime)
	p.Sample = &r
	if !r.OK {
		p.Passes = 0
		p.Failures++
		p.Status = "failed"
		p.Message = "访问异常，等待下一轮复查"
		if p.Failures >= 3 && !p.Alarm {
			p.Alarm = true
			p.Ack = ""
			p.Reminder = ""
			p.record(now, "SYSTEM", "连续三次失败，已触发提醒")
		}
		if p.Alarm {
			p.Message = "访问异常，请核实院网与服务器"
		}
		return
	}
	p.Success = p.Last
	p.Failures = 0
	p.Passes++
	p.Status = "ok"
	p.Message = "网页与网关检查通过"
	if p.Alarm {
		p.Message = "访问已恢复，等待第二次复查"
		if p.Passes >= 2 {
			p.Message = "连续两次恢复，请人工验收"
			if p.Passes == 2 {
				p.record(now, "SYSTEM", "访问复查通过，等待验收")
			}
		}
	}
}
func (p planState) shouldNotify(now time.Time) bool {
	return p.Enabled && p.Alarm && p.Ack == "" && elapsed(now, p.Reminder) >= 15*time.Minute
}
func (p *planState) acknowledge(who string, now time.Time) error {
	if !p.Enabled || !p.Alarm || p.Ack != "" || !actorID.MatchString(who) {
		return planErr
	}
	p.Ack = who
	p.record(now, who, "已收到提醒，后续不重复弹窗")
	return nil
}
func (p *planState) accept(who string, now time.Time) error {
	if !p.Enabled || !p.Alarm || p.Passes < 2 || elapsed(now, p.Last) > 10*time.Minute || !actorID.MatchString(who) {
		return planErr
	}
	p.Alarm = false
	p.Ack = ""
	p.Message = "恢复已验收"
	p.record(now, who, p.Message)
	return nil
}

func dbGrant(db pgTarget) string {
	return fmt.Sprintf("%x", sha256.Sum256([]byte(db.host+"\x00"+db.port+"\x00"+db.db+"\x00"+db.user)))
}
func backupTarget(t task) (pgTarget, error) {
	if !t.editAllowed() || pendingState(t.root) != "" || reviewBlocked(t.root) || activePortRecord(t.root) {
		return pgTarget{}, targetErr
	}
	db, e := t.target("mrr_ops_backup")
	if e != nil || !exactPass(db) {
		return pgTarget{}, targetErr
	}
	for _, name := range []string{"psql", "pg_dump", "pg_restore"} {
		if _, e = t.pg.tool(name); e != nil {
			return pgTarget{}, targetErr
		}
	}
	return db, nil
}
func (p *planState) scheduledDump(t task) (err error) {
	if !same(p.Root, t.root) || p.Revoked || p.Keep < 0 || p.Keep > maxKeep {
		return targetErr
	}
	release, e := t.pc.lock()
	if e != nil {
		return errors.New("已有运维操作占用，请在结束后手动备份")
	}
	defer release()
	event, e := beginEvent(t.root, scheduledBackup, "", nil)
	if e != nil {
		return eventErr
	}
	defer event.finish(&err)
	db, e := backupTarget(t)
	if e != nil {
		return e
	}
	if dbGrant(db) != p.Grant {
		p.Revoked = true
		return errors.New("数据库目标已变化，未连接，请重新授权")
	}
	dir, e := archiveDir(t.root, true)
	if e != nil {
		return errors.New("受限归档目录无法核实")
	}
	if e = event.step("归档核验"); e != nil {
		return eventErr
	}
	a, e := t.dumpArchive(dir, db)
	if e != nil {
		return e
	}
	event.Reference = a.ID
	a.Automatic = true
	a.Rolling = p.Keep > 0
	a.Origin = p.origin(a)
	if e = a.store(dir); e != nil {
		return errors.New("备份记录未写入，请核实本机归档，勿重复执行")
	}
	if p.Keep > 0 {
		// The dump is already durable. Failure to retire old copies is
		// a separate warning, never a reason to repeat this backup.
		p.Removed, e = p.rotate(dir, a)
		if e != nil {
			p.Cleanup = fmt.Sprintf("备份已完成，已清理 %d 份，滚动清理未完成，请核实归档和剩余空间", p.Removed)
		}
	}
	return nil
}

// Claim a local calendar day before starting I/O. Even an interrupted job
// must not retry a possibly completed dump without an operator's review.
func (p *planState) daily(now time.Time, save func() error, run func() error) error {
	if !p.Enabled || p.Mode != dailyMode || !p.rule().valid() {
		return planErr
	}
	due := appointment(now, p.Clock)
	today := now.Format(time.DateOnly)
	if !p.rule().matches(now) || now.Before(due) || p.Day >= today || due.Format(time.DateTime) <= p.Started {
		return nil
	}
	p.Day = today
	p.Last = now.Format(time.DateTime)
	p.Cleanup, p.Removed = "", 0
	p.Status = "running"
	p.Message = "正在备份并校验"
	if save() != nil {
		return planErr
	}
	var err error
	if now.Sub(due) > 2*time.Hour {
		err = errors.New("错过两小时备份窗口，请手动补备份")
	} else {
		err = run()
	}
	end := time.Now()
	if err != nil {
		p.Status = "failed"
		p.Message = err.Error()
		p.Alarm = true
		p.Ack = ""
		p.Reminder = ""
	} else {
		p.Status = "ok"
		p.Success = end.Format(time.DateTime)
		p.Message = "备份已完成，摘要与归档目录校验通过"
		if p.Keep > 0 {
			p.Message += fmt.Sprintf("，清理 %d 份旧备份", p.Removed)
		}
		p.Alarm = p.Cleanup != ""
		if p.Alarm {
			p.Message = p.Cleanup
			p.Reminder = ""
		}
		p.Ack = ""
	}
	p.record(end, "SYSTEM", p.Message)
	if save() != nil {
		return planErr
	}
	return err
}
