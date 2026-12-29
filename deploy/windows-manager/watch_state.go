package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"time"
)

const dutyFile = "watch.json"

var errDuty = errors.New("值守记录或权限异常，请核实受限目录和实例")

type WatchRules struct {
	Weekly   bool `json:"weekly"`
	Minutes  int  `json:"minutes"`
	Limits   bool `json:"limits"`
	Images   bool `json:"images"`
	Database bool `json:"database"`
}
type Probe struct {
	ID    string `json:"id"`
	Name  string `json:"name"`
	Group string `json:"group"`
	State string `json:"state"`
	Note  string `json:"note"`
	Key   string `json:"key"`
}
type DiskPoint struct {
	Day  string  `json:"day"`
	Free float64 `json:"free"`
}
type WatchDisk struct {
	ID     string      `json:"id"`
	Name   string      `json:"name"`
	Total  float64     `json:"total"`
	Free   float64     `json:"free"`
	Points []DiskPoint `json:"points"`
}
type BackupProof struct {
	Generated  string `json:"generated"`
	Checked    string `json:"checked"`
	Drill      string `json:"drill"`
	External   int    `json:"external"`
	Unverified int    `json:"unverified"`
	Same       bool   `json:"same"`
}
type Alarm struct {
	ID         string `json:"id"`
	Code       string `json:"code"`
	Name       string `json:"name"`
	Evidence   string `json:"evidence"`
	First      string `json:"first"`
	Last       string `json:"last"`
	Hits       int    `json:"hits"`
	Priority   string `json:"priority"`
	Owner      string `json:"owner"`
	Ack        string `json:"ack"`
	Shown      string `json:"shown"`
	Verified   string `json:"verified"`
	Closed     string `json:"closed"`
	NeedsCheck bool   `json:"needsCheck"`
}
type DutyView struct {
	Enabled   bool        `json:"enabled"`
	Rules     WatchRules  `json:"rules"`
	Last      string      `json:"last"`
	Heart     string      `json:"heart"`
	Sender    string      `json:"sender"`
	Stale     bool        `json:"stale"`
	SampleOld bool        `json:"sampleOld,omitempty"`
	Signal    string      `json:"signal"`
	Current   string      `json:"current"`
	Silenced  string      `json:"silenced"`
	Until     string      `json:"until"`
	Test      string      `json:"test"`
	Alarms    []Alarm     `json:"alarms"`
	Probes    []Probe     `json:"probes"`
	Disks     []WatchDisk `json:"disks"`
	Proof     BackupProof `json:"proof"`
	Events    []DutyEvent `json:"events"`
}
type DutyEvent struct {
	Time     string `json:"time"`
	Title    string `json:"title"`
	Operator string `json:"operator"`
	Previous string `json:"previous,omitempty"`
}
type watchState struct {
	DutyView
	Started      string
	Grants       map[string]string
	Consecutive  map[string]int
	TestID       string
	LastReminder string
	Revision     string
}

func dutyDir(root string, create bool) (string, error) {
	dir, e := protectedDir(root)
	if e != nil {
		return "", e
	}
	p := filepath.Join(dir, "manager-watch")
	if _, e = os.Lstat(p); os.IsNotExist(e) {
		if !create {
			return "", nil
		}
		if newPrivateDir(p) != nil {
			return "", errDuty
		}
	}
	if !normalTree(p) || !privatePath(p, true) {
		return "", errDuty
	}
	return p, nil
}
func readDuty(dir string) (watchState, error) {
	d := watchState{DutyView: DutyView{Rules: WatchRules{Minutes: 5}}, Grants: map[string]string{}, Consecutive: map[string]int{}}
	if dir == "" {
		return d, nil
	}
	path := filepath.Join(dir, dutyFile)
	v, e := readRegular(path, 8<<20)
	if os.IsNotExist(e) {
		return d, nil
	}
	if e != nil || !privatePath(path, false) || json.Unmarshal([]byte(v), &d) != nil || !slices.Contains([]int{5, 10, 15}, d.Rules.Minutes) || d.Consecutive == nil || d.Grants == nil || !validStamp(d.Last) || !validStamp(d.Heart) || !validStamp(d.Until) || !validStamp(d.Started) || !validStamp(d.Sender) || !validStamp(d.LastReminder) || d.Enabled && d.Started == "" {
		return watchState{}, errDuty
	}
	for _, a := range d.Alarms {
		if recordTime(a.ID) == "" || !validStamp(a.Verified) || !validStamp(a.Closed) || !validStamp(a.Last) || !validStamp(a.First) {
			return watchState{}, errDuty
		}
	}
	return d, nil
}
func (d *watchState) save(dir string) error {
	if !privatePath(dir, true) {
		return errDuty
	}
	d.Revision = newID()
	b, e := json.Marshal(d)
	if e != nil || len(b) > 8<<20 {
		return errDuty
	}
	return storeRecord(dir, dutyFile, string(b))
}
func (d *watchState) event(t time.Time, who, title string) {
	d.Events = append([]DutyEvent{{Time: t.Format(time.DateTime), Title: title, Operator: who}}, d.Events...)
}
func (d *watchState) view(who string, t time.Time) DutyView {
	v := d.DutyView
	v.Current = who
	v.Stale = d.expired(t)
	v.SampleOld = d.Last != "" && elapsed(t, d.Last) > time.Duration(2*d.Rules.Minutes)*time.Minute
	if v.Until != "" && t.Format(time.DateTime) >= v.Until {
		v.Silenced = ""
		v.Until = ""
	}
	if v.Enabled {
		if v.Sender == "" && elapsed(t, d.Started) > 3*time.Minute {
			v.Signal = "提醒任务心跳过期，请检查任务首次运行结果"
		} else if v.Sender == "" {
			v.Signal = "等待提醒任务首次运行"
		} else if elapsed(t, v.Sender) > 3*time.Minute {
			v.Signal = "提醒任务心跳过期，请核对系统任务"
		} else {
			v.Signal = "提醒任务运行中"
		}
	} else {
		v.Signal = "未启用关窗值守"
	}
	v.Events = v.Events[:min(len(v.Events), 100)]
	// The full audit remains private. Do not page out an open alarm.
	v.Alarms = nil
	for i, a := range d.Alarms {
		if a.Closed == "" && (v.Stale || elapsed(t, a.Verified) > time.Duration(2*d.Rules.Minutes)*time.Minute) {
			a.Verified = ""
		}
		if a.Closed == "" || i < 100 {
			v.Alarms = append(v.Alarms, a)
		}
	}
	return v
}
func elapsed(t time.Time, stamp string) time.Duration {
	a, e := time.ParseInLocation(time.DateTime, stamp, t.Location())
	if e != nil || t.Before(a) {
		return time.Duration(1<<63 - 1)
	}
	return t.Sub(a)
}
func (d *watchState) expired(t time.Time) bool {
	return d.Enabled && elapsed(t, or(d.Heart, d.Started)) > time.Duration(2*d.Rules.Minutes)*time.Minute
}
func (d *watchState) alarm(id string) *Alarm {
	for i := range d.Alarms {
		if d.Alarms[i].ID == id {
			return &d.Alarms[i]
		}
	}
	return nil
}
func (d *watchState) observe(p Probe, t time.Time) {
	var a *Alarm
	for i := range d.Alarms {
		if d.Alarms[i].Code == p.ID && d.Alarms[i].Closed == "" {
			a = &d.Alarms[i]
			break
		}
	}
	stamp := t.Format(time.DateTime)
	if p.State != "异常" {
		d.Consecutive[p.ID] = 0
		if a != nil {
			if p.State == "通过" && !a.NeedsCheck {
				if a.Verified == "" {
					d.event(t, "", "复查通过，等待人工验收 · "+p.Name)
				}
				a.Verified = stamp
			} else {
				a.Verified = ""
			}
		}
		return
	}
	d.Consecutive[p.ID]++
	need := 1
	if strings.HasPrefix(p.ID, "ba0") {
		need = 3
	}
	if a != nil {
		if a.Verified != "" {
			d.LastReminder = ""
			a.Ack = ""
			a.Shown = ""
			a.Verified = ""
			d.event(t, "", "异常再次出现 · "+p.Name)
		}
		a.Last = stamp
		a.Hits++
		a.Evidence = p.Note
		return
	}
	if d.Consecutive[p.ID] < need {
		return
	}
	priority := "紧急"
	if strings.HasPrefix(p.ID, "disk-") || p.ID == "drill" {
		priority = "预警"
	}
	d.LastReminder = ""
	d.Alarms = append([]Alarm{{ID: newID(), Code: p.ID, Name: p.Name, First: stamp, Last: stamp, Hits: need, Priority: priority, Evidence: p.Note}}, d.Alarms...)
	d.event(t, "", "新告警 · "+p.Name)
}
func (d *watchState) clock(t time.Time) {
	if d.Until != "" && t.Format(time.DateTime) >= d.Until {
		d.event(t, "", "节点维护到期，恢复提醒")
		d.Silenced = ""
		d.Until = ""
		d.LastReminder = ""
	}
	if !d.Enabled {
		return
	}
	p := Probe{ID: "monitor", Name: "后台巡检心跳", State: "通过"}
	if d.expired(t) {
		p.State = "异常"
		p.Note = "超过两个巡检周期没有新心跳"
	} else if d.Heart == "" {
		p.State = "未检查"
	}
	d.observe(p, t)
}
func (d *watchState) update(kind, id, who string, t time.Time) error {
	a := d.alarm(id)
	if who == "" || !actorID.MatchString(who) {
		return errDuty
	}
	stamp := t.Format(time.DateTime)
	if kind == "test" && d.Enabled {
		d.TestID = newID()
		d.Test = "等待接收"
		d.LastReminder = ""
		d.event(t, who, "已发起本机提醒测试")
		return nil
	}
	if kind == "unmute" && d.Silenced != "" && id == d.Silenced {
		d.Silenced = ""
		d.Until = ""
		d.LastReminder = ""
		d.event(t, who, "已结束节点维护")
		return nil
	}
	if a == nil || a.Closed != "" {
		return errors.New("告警已变化，请刷新")
	}
	msg := ""
	previous := ""
	switch kind {
	case "takeover":
		if a.Owner == "" || a.Owner == who || !actorID.MatchString(a.Owner) {
			return errors.New("认领状态已改变，请刷新")
		}
		previous = a.Owner
		a.Owner = who
		a.Verified = ""
		a.NeedsCheck = true
		msg = "已确认接手，须由接班人复查"
	case "ack":
		if a.Ack != "" {
			return errors.New("该提醒已确认")
		}
		a.Ack = who
		msg = "已确认收到"
	case "claim":
		if a.Owner != "" {
			return errors.New("已由管理员认领，请刷新")
		}
		a.Owner = who
		a.Ack = who
		msg = "已认领"
	case "resolve":
		if a.NeedsCheck || a.Owner != who || a.Verified == "" || d.expired(t) || elapsed(t, a.Verified) > time.Duration(2*d.Rules.Minutes)*time.Minute {
			return errors.New("仅认领人可在复查通过且证据有效时验收")
		}
		a.Closed = stamp
		msg = "已人工验收"
		if d.Silenced == id {
			d.Silenced = ""
			d.Until = ""
		}
	case "mute":
		if !strings.HasPrefix(a.Code, "ba0") || d.Silenced != "" {
			return errors.New("只可对一个异常影像节点设置维护")
		}
		d.Silenced = id
		d.Until = t.Add(30 * time.Minute).Format(time.DateTime)
		msg = "限定节点维护 30 分钟"
	default:
		return errors.New("不支持的告警操作")
	}
	d.event(t, who, msg+" · "+a.Name)
	d.Events[0].Previous = previous
	return nil
}
func (d *watchState) waiting(t time.Time) []string {
	if !d.Enabled {
		return nil
	}
	var ids []string
	if d.TestID != "" {
		ids = append(ids, d.TestID)
	}
	for _, a := range d.Alarms {
		if a.Closed == "" && a.Ack == "" && a.ID != d.Silenced {
			ids = append(ids, a.ID)
		}
	}
	return ids
}
func (d *watchState) receipt(ids []string, who string, yes bool, t time.Time) {
	if !actorID.MatchString(who) {
		return
	}
	for _, id := range ids {
		if id == d.TestID && id != "" {
			d.Test = "已展示，未确认"
			if yes {
				d.Test = "管理员已确认"
				d.TestID = ""
				d.event(t, who, "本机提醒测试通过")
			}
		} else if a := d.alarm(id); a != nil && a.Closed == "" && a.Ack == "" && a.ID != d.Silenced {
			a.Shown = t.Format(time.DateTime)
			if yes {
				a.Ack = who
				d.event(t, who, "已确认收到 · "+a.Name)
			}
		}
	}
}
func (d *watchState) summary(t time.Time) Scan {
	text := []string{"MRR 值班交接摘要", t.Format(time.DateTime)}
	if !d.Enabled {
		text = append(text, "后台巡检未启用")
	} else if d.expired(t) || d.Heart == "" {
		text = append(text, "巡检记录待复核")
	} else {
		text = append(text, "巡检心跳有效")
	}
	if !d.Rules.Limits {
		text = append(text, "容量及备份时效未启用")
	} else {
		text = append(text, "已启用容量及备份时效提醒")
	}
	if d.Enabled && (d.Sender == "" || elapsed(t, d.Sender) > 3*time.Minute) {
		text = append(text, "提醒任务待核实")
	}
	if d.Last != "" && validStamp(d.Last) {
		text = append(text, "最近采集　"+d.Last)
		passed, failed, unknown := 0, 0, 0
		for _, p := range d.Probes {
			switch p.State {
			case "通过":
				passed++
			case "异常":
				failed++
			default:
				unknown++
			}
		}
		text = append(text, fmt.Sprintf("上次结果　通过 %d　异常 %d　其他待核实 %d", passed, failed, unknown))
	}
	text = append(text, "未结事项")
	count := 0
	for _, a := range d.Alarms {
		if a.Closed != "" {
			continue
		}
		count++
		label := map[string]string{"entry": "入口", "backend": "后端", "db": "只读数据库检查", "ocr": "识别队列", "export": "导出暂存", "backup": "备份时效", "drill": "演练时效", "monitor": "巡检心跳", "ba01": "影像连接", "ba02": "影像连接", "ba03": "影像连接"}[a.Code]
		state := "待认领"
		if a.Owner != "" {
			state = "已认领"
		}
		if a.Verified != "" {
			state = "待人工复核"
		}
		text = append(text, fmt.Sprintf("%s　%s", or(label, "容量或其他检查"), state))
	}
	if count == 0 {
		text = append(text, "暂无记录，请核对巡检范围与时效")
	}
	return Scan{ID: randomText(16), Time: t.Format(time.DateTime), Text: strings.Join(text, "\r\n") + "\r\n"}
}
