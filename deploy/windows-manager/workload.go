package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"os/user"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

type WorkItem struct {
	Name     string `json:"name"`
	Queued   int64  `json:"queued"`
	InFlight int64  `json:"inFlight"`
	Oldest   string `json:"oldest"`
}
type DrainStamp struct {
	Time   string `json:"time"`
	Action string `json:"action"`
	Phase  string `json:"phase"`
	State  string `json:"state"`
}
type TaskCheck struct {
	Previous []DrainStamp `json:"previous"`
	State    string       `json:"state"`
	Time     string       `json:"time"`
	Reason   string       `json:"reason"`
	Items    []WorkItem   `json:"items"`
	sampled  time.Time
}
type workSource struct{ name, table, condition, queue, clock string }

// Mirror BackendRestartService's durable jobs and include the independent
// migration fence. Expose counts/times only. Paused OCR still blocks stop.
var workSources = []workSource{
	{"病案导出", "archive_export_job", "status IN ('PENDING','PROCESSING')", "status='PENDING'", "created_at"},
	{"OCR 批次", "mr_ocr_batch", "status IN ('RUNNING','PAUSED','CANCEL_REQUESTED')", "status='PAUSED'", "created_at"},
	{"迁移任务", "migration_job", "status IN ('pending','running','cancelling')", "status='pending'", "created_at"},
	{"迁移中的影像", "mr_scan", "migration_status='migrating'", "false", ""},
	{"智能分类", "mr_smart_classification_job", "status IN ('PENDING','RUNNING','CANCEL_REQUESTED')", "status='PENDING'", "created_at"},
	{"病案清单", "mrr_archive_manifest", "status IN ('PENDING','RUNNING')", "status='PENDING'", "created_at"},
	{"数据质控", "mrr_data_quality_run", "task_managed AND status IN ('PENDING','RUNNING','CANCEL_REQUESTED')", "status='PENDING'", "started_at"},
	{"迁移执行锁", "migration_execution_fence", "true", "false", "acquired_at"},
}

func workSQL() string {
	var terms []string
	for n, w := range workSources {
		clock := "NULL::text"
		if w.clock != "" {
			clock = fmt.Sprintf("to_char(min(%s), 'YYYY-MM-DD HH24:MI:SS')", w.clock)
		}
		terms = append(terms, fmt.Sprintf("SELECT %d AS id, count(*) FILTER (WHERE %s), count(*) FILTER (WHERE NOT (%s)), %s FROM app.%s WHERE %s", n, w.queue, w.queue, clock, w.table, w.condition))
	}
	return "SELECT * FROM (" + strings.Join(terms, " UNION ALL ") + ") AS q WHERE current_setting('server_version_num')::int/10000=16 AND NOT pg_is_in_recovery() AND current_user='mrr_ops_read' AND current_setting('transaction_read_only')='on' AND NOT (SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname=current_user) ORDER BY id"
}
func unknownTasks(reason string) TaskCheck {
	return TaskCheck{State: "unknown", Time: time.Now().Format(time.DateTime), Reason: reason, Items: []WorkItem{}}
}
func parseWorkload(data string, when time.Time) TaskCheck {
	invalid := unknownTasks("任务快照缺项或当前数据库不适用，请核查版本、权限及主库状态。")
	lines := strings.Split(data, "\n")
	if len(lines) != len(workSources) {
		return invalid
	}
	s := TaskCheck{State: "clear", Time: when.Format(time.DateTime), sampled: when}
	for n, line := range lines {
		cols := strings.Split(strings.TrimSuffix(line, "\r"), "|")
		if len(cols) != 4 || cols[0] != strconv.Itoa(n) {
			return invalid
		}
		queue, e1 := strconv.ParseInt(cols[1], 10, 48)
		active, e2 := strconv.ParseInt(cols[2], 10, 48)
		if e1 != nil || e2 != nil || queue < 0 || active < 0 {
			return invalid
		}
		if cols[3] != "" {
			if _, e := time.Parse(time.DateTime, cols[3]); e != nil {
				return invalid
			}
		}
		if active+queue > 0 {
			s.State = "busy"
		}
		s.Items = append(s.Items, WorkItem{workSources[n].name, queue, active, cols[3]})
	}
	return s
}
func readWorkload(t task) TaskCheck {
	db, e := t.target("mrr_ops_read")
	if e != nil {
		return unknownTasks(e.Error())
	}
	started := time.Now()
	data, e := t.pg.query(db, workSQL())
	if e != nil {
		return unknownTasks(e.Error())
	}
	return parseWorkload(data, started)
}
func (t task) checkTasks() TaskCheck {
	if t.workload == nil || !t.editAllowed() {
		return unknownTasks("未取得当前实例的任务查询授权")
	}
	s := t.workload(t)
	if s.State == "unknown" {
		return s
	}
	if len(s.Items) != len(workSources) || s.sampled.IsZero() || time.Since(s.sampled) > 30*time.Second || s.sampled.After(time.Now()) {
		return unknownTasks("任务快照过期或不完整，请重新查询")
	}
	for _, r := range s.Items {
		if r.InFlight > 0 || r.Queued > 0 {
			s.State = "busy"
		}
	}
	return s
}
func (l *Live) Workload(root string) (TaskCheck, error) {
	if !l.busy.TryLock() {
		return TaskCheck{}, errBusy
	}
	defer l.busy.Unlock()
	if !same(root, l.job.root) || !l.job.editAllowed() {
		return TaskCheck{}, errors.New("任务查询需要管理员和可信实例")
	}
	sample := l.job.checkTasks()
	if dir, e := protectedDir(root); e == nil {
		sample.Previous = lastChecks(dir)
	}
	return sample, nil
}

type Exception struct {
	Time   string `json:"time"`
	Action string `json:"action"`
}

func (l *Live) Exceptions(root string) ([]Exception, error) {
	if !l.busy.TryLock() {
		return nil, errBusy
	}
	defer l.busy.Unlock()
	if !same(root, l.job.root) || !l.job.editAllowed() {
		return nil, errors.New("无法核实实例或权限")
	}
	dir, e := protectedDir(root)
	if e != nil {
		return nil, e
	}
	ids, e := recordIDs(dir, "manager-drain-", ".json")
	if e != nil {
		return nil, e
	}
	rows := []Exception{}
	for _, id := range ids[:min(len(ids), 20)] {
		raw, e := readRegular(filepath.Join(dir, "manager-drain-"+id+".json"), 1024)
		var x Exception
		if e != nil || json.Unmarshal([]byte(raw), &x) != nil || (x.Action != stop && x.Action != restart && x.Action != deploy) {
			x.Action = "记录异常"
		}
		x.Time = recordTime(id)
		rows = append(rows, x)
	}
	return rows, nil
}

const drainRecord = "manager-task-checks.json"

func lastChecks(dir string) []DrainStamp {
	var rows []DrainStamp
	b, e := readRegular(filepath.Join(dir, drainRecord), 2048)
	if e != nil || json.Unmarshal([]byte(b), &rows) != nil || len(rows) > 3 {
		return nil
	}
	for _, v := range rows {
		if !validStamp(v.Time) || v.Time == "" || (v.Action != stop && v.Action != restart && v.Action != deploy) || (v.State != "busy" && v.State != "clear" && v.State != "unknown") || (v.Phase != "维护前" && v.Phase != "维护后" && v.Phase != "例外复核") {
			return nil
		}
	}
	return rows
}

// Only the last attempted operation is retained. History never authorizes
// stopping a service. The exception log is independent and append-only.
func (t task) recordCheck(action, phase string, s TaskCheck) {
	dir, e := protectedDir(t.root)
	if e != nil || !t.pc.admin() {
		return
	}
	var rows []DrainStamp
	if phase != "维护前" {
		rows = lastChecks(dir)
	}
	if len(rows) > 0 && rows[0].Action != action {
		rows = nil
	}
	rows = append(rows, DrainStamp{or(s.Time, time.Now().Format(time.DateTime)), action, phase, s.State})
	data, _ := json.Marshal(rows)
	if storeRecord(dir, drainRecord, string(data)) != nil {
		t.log("本次任务检查摘要无法保存")
	}
}

func (t task) drainCheck(action string, s snapshot, final bool) error {
	t.log("只读复核后台任务与迁移执行锁")
	sample := t.checkTasks()
	t.recordCheck(action, map[bool]string{true: "维护后", false: "维护前"}[final], sample)
	if sample.State == "busy" {
		return errors.New("存在未完成任务或迁移执行锁，请先查看业务任务。未停服。")
	}
	if sample.State == "clear" {
		return nil
	}
	if !final {
		if !t.confirm("任务状态未知\n" + sample.Reason + "\n\n建议取消，先复查业务任务。只有在已获授权的维护窗口，且能独立核实任务排空时才继续。确认先进入维护并复查？") {
			return errors.New("未取得任务排空依据，未停服")
		}
		return nil
	}
	if !t.pc.admin() || s.entry != "维护响应 503" || s.config.maintenance != "开启" || !s.belongs() {
		return errors.New("未核实维护状态或权限")
	}
	if !t.confirm("人工排空确认（1/2）\n"+sample.Reason+"\n\n已在授权窗口独立核查导出、OCR、迁移、质控、外部写入、计划任务和其他操作者，确认全部排空？") ||
		!t.confirm("例外授权（2/2）\n操作    "+action+"\n\n将记录本机管理员身份、时间、操作和人工核实结果。确认承担此次例外并继续？") {
		return errDrainCancelled
	}
	if !t.editAllowed() || !unchanged(s, inspect(t.pc, t.root)) {
		return errors.New("服务或维护状态已变化，拒绝例外")
	}
	again := t.checkTasks()
	t.recordCheck(action, "例外复核", again)
	if again.State == "busy" {
		return errors.New("再次检查发现未完成任务，拒绝例外")
	}
	dir, e := protectedDir(t.root)
	who, err := user.Current()
	if e != nil || err != nil || who.Uid == "" {
		return errors.New("无法记录人工核对身份，未停服")
	}
	id := newID()
	b, _ := json.Marshal(map[string]string{"action": action, "operator": who.Uid, "time": recordTime(id), "reason": "unknown", "decision": "manual-drain-approved"})
	if writeNew(filepath.Join(dir, "manager-drain-"+id+".json"), string(b)) != nil {
		return errors.New("无法写入例外记录，未停服")
	}
	t.log("已记录维护窗口人工排空例外")
	return nil
}
