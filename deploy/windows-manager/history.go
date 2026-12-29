package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"os/user"
	"path/filepath"
	"regexp"
	"slices"
	"sort"
	"strings"
	"time"
)

// Only predefined labels and opaque local IDs may enter the journal.
// Never log input maps, raw errors, configuration values or program output.
type Event struct {
	ID        string   `json:"id"`
	Time      string   `json:"time"`
	Operator  string   `json:"operator"`
	Task      string   `json:"task"`
	Phase     string   `json:"phase"`
	Result    string   `json:"result"`
	Keys      []string `json:"keys"`
	Backup    string   `json:"backup"`
	Reference string   `json:"reference"`
	Reason    string   `json:"reason"`
}
type HistoryPage struct {
	Rows  []Event `json:"rows"`
	Count int     `json:"count"`
	Bad   int     `json:"bad"`
}
type eventWriter struct {
	Event
	dir string
}

var eventKinds = []string{"按时间隔离恢复", "隔离副本验收", changePortAction, restorePortAction, start, stop, restart, pause, resume, deploy, firstInstall, saveConfig, "备份配置", "恢复配置", "配置验收", "单项恢复", "手动备份数据库", "定时备份数据库", "登记院方备份", "重新校验归档", "隔离恢复演练", "复核数据库"}
var eventPhases = []string{"核对现场", "复核配置", "备份与写入", "核实验收", "开启维护", "恢复入口", "启动后端", "启动网关", "归档核验", "临时还原", "手动备份", "读取主库"}
var eventResults = []string{"running", "failed", "ok", "cancelled"}
var actorID = regexp.MustCompile(`^(?:S-1-[0-9]+(?:-[0-9]+){1,16}|[0-9]{1,20})$`)
var eventErr = errors.New("操作记录不可用，请核实受限目录、权限和可用空间")

func validEvent(x Event) bool {
	if recordTime(x.ID) == "" || !actorID.MatchString(x.Operator) || !validStamp(x.Time) || x.Time == "" || !validKeys(x.Keys) {
		return false
	}
	if x.Reason != "" && !slices.Contains(changeReasons, x.Reason) {
		return false
	}
	if x.Backup != "" && recordTime(x.Backup) == "" || x.Reference != "" && recordTime(x.Reference) == "" {
		return false
	}
	return slices.Contains(eventKinds, x.Task) && slices.Contains(eventResults, x.Result) && (slices.Contains(eventPhases, x.Phase) || slices.Contains(setupSteps, x.Phase) || slices.Contains(stepNames, x.Phase))
}
func historyDir(root string, create bool) (string, error) {
	base, e := protectedDir(root)
	if e != nil {
		return "", e
	}
	d := filepath.Join(base, "manager-history")
	if _, e = os.Lstat(d); os.IsNotExist(e) {
		if !create {
			return "", nil
		}
		if newPrivateDir(d) != nil {
			return "", eventErr
		}
	}
	if !normalTree(d) || !privatePath(d, true) {
		return "", eventErr
	}
	return d, nil
}
func beginEvent(root, action, category string, keys []string) (*eventWriter, error) {
	d, e := historyDir(root, true)
	if e != nil {
		return nil, e
	}
	who, e := user.Current()
	if e != nil {
		return nil, eventErr
	}
	x := &eventWriter{Event{ID: newID(), Time: time.Now().Format(time.DateTime), Task: action, Phase: "核对现场", Operator: who.Uid, Result: "running", Keys: keys, Reason: category}, d}
	if !validEvent(x.Event) {
		return nil, eventErr
	}
	b, _ := json.Marshal(x.Event)
	if writeNew(filepath.Join(d, "op-"+x.ID+".json"), string(b)) != nil {
		return nil, eventErr
	}
	return x, nil
}
func (x *eventWriter) step(phase string) error {
	if x == nil {
		return nil
	}
	x.Phase = phase
	if !validEvent(x.Event) || !privatePath(x.dir, true) {
		return eventErr
	}
	b, _ := json.Marshal(x.Event)
	if storeRecord(x.dir, "op-"+x.ID+".json", string(b)) != nil {
		return eventErr
	}
	return nil
}
func (x *eventWriter) finish(err *error) {
	x.Result = "ok"
	if *err != nil {
		x.Result = "failed"
	}
	if errors.Is(*err, errDrainCancelled) || errors.Is(*err, errReviewCancelled) {
		x.Result = "cancelled"
	}
	if x.step(x.Phase) != nil {
		*err = errors.Join(*err, errors.New("最终记录未落盘，操作可能已执行。请保留现场并复核，勿重复提交"))
	}
}
func readEvent(d, id string) (Event, error) {
	if d == "" || recordTime(id) == "" {
		return Event{}, eventErr
	}
	p := filepath.Join(d, "op-"+id+".json")
	if !privatePath(p, false) {
		return Event{}, eventErr
	}
	s, e := readRegular(p, 8192)
	var x Event
	if e != nil || json.Unmarshal([]byte(s), &x) != nil || x.ID != id || !validEvent(x) {
		return Event{}, eventErr
	}
	return x, nil
}
func (t task) mayReadHistory(root string) bool {
	if !same(root, t.root) || !t.pc.admin() {
		return false
	}
	if !normalTree(root) {
		return false
	}
	// Services in transition can still be identified by their registered roots.
	if same(t.pc.service(backend).root, root) && same(t.pc.service(gateway).root, root) {
		return true
	}
	// A partially registered install still needs a readable handover.
	if setupState(root) == "" || setupState(root) == "完成" {
		return false
	}
	for _, id := range []string{backend, gateway} {
		s := t.pc.service(id)
		if s.state != "未安装" && !same(s.root, root) {
			return false
		}
	}
	return true
}
func (l *Live) History(root, day, kind, result string, page int) (HistoryPage, error) {
	out := HistoryPage{Rows: []Event{}}
	if !l.busy.TryLock() {
		return out, errBusy
	}
	defer l.busy.Unlock()
	if !l.job.mayReadHistory(root) {
		return out, errors.New("仅限本机管理员查看当前实例的记录")
	}
	_, badDate := time.Parse(time.DateOnly, day)
	if page < 0 || page > 1000000 || day != "" && badDate != nil || kind != "" && !slices.Contains(eventKinds, kind) || result != "" && !slices.Contains(eventResults, result) {
		return out, errors.New("历史筛选条件无效")
	}
	d, e := historyDir(root, false)
	if e != nil || d == "" {
		return out, e
	}
	ids, e := recordIDs(d, "op-", ".json")
	if e != nil {
		return out, e
	}
	// IDs sort by UTC second. Use the write time to disambiguate the same second.
	for i, id := range ids {

		if i == 0 || ids[i-1][:16] != id[:16] {
			end := i + 1
			for end < len(ids) && ids[end][:16] == id[:16] {
				end++
			}
			if end > i+1 {
				mt := map[string]time.Time{}
				for _, k := range ids[i:end] {
					if info, e := os.Lstat(filepath.Join(d, "op-"+k+".json")); e == nil {
						mt[k] = info.ModTime()
					}
				}
				batch := ids[i:end]
				sort.SliceStable(batch, func(a, b int) bool { return mt[batch[a]].After(mt[batch[b]]) })
			}
		}
		r, err := readEvent(d, ids[i])
		if err != nil {
			out.Bad++
			continue
		}
		if day != "" && !strings.HasPrefix(r.Time, day) || kind != "" && kind != r.Task || result != "" && result != r.Result {
			continue
		}
		if out.Count/30 == page {
			out.Rows = append(out.Rows, r)
		}
		out.Count++
	}
	return out, nil
}
func eventReport(x Event, demo bool) Scan {
	verdict := map[string]string{"running": "结果待核实", "ok": "完成", "failed": "未完成", "cancelled": "已取消"}[x.Result]
	lead := "MRR 运维交接摘要"
	if demo {
		lead += "（演练）"
	}
	return Scan{ID: randomText(16), Demo: demo, Time: x.Time, Text: fmt.Sprintf("%s\r\n时间　%s\r\n操作　%s\r\n最后阶段　%s\r\n结果　%s\r\n", lead, x.Time, x.Task, x.Phase, verdict)}
}
func (d *Desktop) OperationReport(root, id string) (Scan, error) {
	if d.smoke || !d.busy.TryLock() {
		return Scan{}, errBusy
	}
	defer d.busy.Unlock()
	d.report = Scan{}
	d.reportRoot = ""
	if d.live == nil || !d.live.job.mayReadHistory(root) {
		return Scan{}, eventErr
	}
	dir, e := historyDir(root, false)
	if e != nil {
		return Scan{}, e
	}
	x, e := readEvent(dir, id)
	if e != nil {
		return Scan{}, e
	}
	d.report = eventReport(x, false)
	d.reportRoot = root
	return d.report, nil
}
func (d *Desktop) DemoOperationReport(action, phase, result, stamp string) (Scan, error) {
	if d.smoke || !d.busy.TryLock() {
		return Scan{}, errBusy
	}
	defer d.busy.Unlock()
	x := Event{ID: newID(), Operator: "0", Time: stamp, Task: action, Phase: phase, Result: result}
	if d.live != nil || !validEvent(x) {
		return Scan{}, eventErr
	}
	d.report = eventReport(x, true)
	return d.report, nil
}
