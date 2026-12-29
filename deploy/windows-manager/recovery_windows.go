package main

import (
	"errors"
	"fmt"
	w "golang.org/x/sys/windows"
	"os"
	"path/filepath"
	"time"
)

type RecoveryIndex struct {
	Recommended string           `json:"recommended"`
	Source      string           `json:"source"`
	Archive     string           `json:"archive"`
	Windows     []RecoveryWindow `json:"windows"`
	Drives      []string         `json:"drives"`
	Last        RecoveryResult   `json:"last"`
	Block       string           `json:"block"`
}

func (l *Live) recoveryAuth(root string) bool {
	return l.job.pc.admin() && dutyActor() != "" && same(root, l.job.root) && localPath(l.job.root) && normalTree(l.job.root)
}

// A read-only inspection may verify the existing tools but must never
// install or repair them, even when the runtime has gone missing.
func checkedRecoveryTools() (pgTools, error) {
	base, e := w.KnownFolderPath(w.FOLDERID_ProgramFiles, 0)
	if e != nil || singlePayload == nil {
		return pgTools{}, errRuntime
	}
	dir := filepath.Join(base, pgFolder)
	raw, e := singlePayload()
	if e != nil || materializePG(raw, dir, false) != nil {
		return pgTools{}, errRuntime
	}
	return pgTools{bin: filepath.Join(dir, "bin")}, nil
}

// Earlier backup workers did not know about rotation.lock. Deny rename
// of the chosen NTFS directory while it is being checked or restored.
func pinBase(v vaultEngine, id string) (func(), error) {
	if recordTime(id) == "" || !vaultDir(v.basePath(id)) {
		return nil, errProof
	}
	handle, err := w.CreateFile(ptr(v.basePath(id)), w.FILE_READ_ATTRIBUTES, w.FILE_SHARE_READ|w.FILE_SHARE_WRITE, nil, w.OPEN_EXISTING, w.FILE_FLAG_BACKUP_SEMANTICS|w.FILE_FLAG_OPEN_REPARSE_POINT, 0)
	if err != nil {
		return nil, errPin
	}
	return func() { _ = w.CloseHandle(handle) }, nil
}

func (l *Live) DatabaseHealth(root string) (DBHealth, error) {
	var h DBHealth
	if !l.busy.TryLock() {
		return h, errBusy
	}
	defer l.busy.Unlock()
	if !l.recoveryAuth(root) {
		return h, vaultAccess
	}
	root = l.job.root
	d, e := localTarget(root)
	if e != nil {
		return h, e
	}
	h.Port = d.port
	pid, ok := pgListener(d.port)
	h.Listener = ok
	if b, e := localBindingFor(d); e == nil && validDrive(b.Volume) {
		h.Capacity, h.Free = driveCapacity(b.Volume)
	}
	if !ok {
		h.Problem = "未核实 PostgreSQL 服务与端口归属，请检查服务状态和占用。不要反复启动。"
		return h, nil
	}
	b, e := localBindingFor(d)
	if e != nil {
		h.Problem = "请先到「设置与升级 → 数据库管理」核实本机实例和专用账号。"
		return h, nil
	}
	pg, e := checkedRecoveryTools()
	if e != nil {
		h.Problem = "受管工具未通过核对，请在数据库管理中检查本机环境。"
		return h, nil
	}
	row, e := pg.safeSQL(d, healthSQL)
	if e != nil {
		h.Problem = "专用账号连接或只读查询失败。请核对保存的连接、授权及服务版本。"
		return h, nil
	}
	if next, ok := pgListener(d.port); !ok || pid != next || !healthMatches(row, b, &h) {
		h.Problem = "未确认同一主库、版本和 MRR 业务表。请检查服务归属，勿重装。"
		return h, nil
	}
	h.Connected = true
	return h, nil
}

func (l *Live) recoverySource(root string) (vaultEngine, error) {
	var v vaultEngine
	if !l.recoveryAuth(root) {
		return v, vaultAccess
	}
	j, e := locatePlan(localMode, false)
	if e != nil || j.home == "" {
		return v, errors.New("未找到本机物理备份计划。单库导出不能按时间恢复")
	}
	var cfg vaultConfig
	if loadVault(j.home, "vault.json", &cfg) != nil || cfg.Instance != l.job.root {
		return v, vaultChanged
	}
	v, e = vaultEngineFor(j, cfg)
	if e != nil || v.local() != nil || !vaultDir(v.chain()) || !vaultDir(v.walDir()) || !segmentOK(cfg.Segment) {
		return v, vaultChanged
	}
	return v, nil
}
func restoreParent(d string) string { return d + `:\MRR-IsolatedRecovery` }
func canUseDisk(d string) bool {
	path := restoreParent(d)
	return validDrive(d) && fixedNTFS(path) && normalTree(filepath.Dir(path)) && (absentLocal(path) || vaultDir(path))
}

func (l *Live) RecoveryTimes(root string) (RecoveryIndex, error) {
	var out RecoveryIndex
	if !l.busy.TryLock() {
		return out, errBusy
	}
	defer l.busy.Unlock()
	l.recoveryProof = nil
	v, e := l.recoverySource(root)
	if e != nil {
		return out, e
	}
	v.tools, e = checkedRecoveryTools()
	if e != nil {
		return out, e
	}
	binding, e := localBindingFor(v.target())
	if e != nil {
		return out, e
	}
	out.Source = binding.Volume
	out.Archive = v.cfg.Spec.Drive
	out.Recommended = recommendVolume(binding.Volume)
	for d := 'C'; d <= 'Z'; d++ {
		if canUseDisk(string(d)) {
			out.Drives = append(out.Drives, string(d))
		}
	}
	var last RecoveryResult
	if e := loadVault(v.chain(), "latest-recovery.json", &last); e == nil {
		if recordTime(last.ID) == "" || !validDrive(last.Drive) {
			return out, vaultInvalid
		}
		out.Last = last
		if !last.Stopped {
			out.Block = "上次隔离实例未确认停止，请先核对进程和受限目录。"
		}
	} else if !os.IsNotExist(e) {
		return out, vaultInvalid
	}
	if !absentLocal(filepath.Join(v.chain(), "rotation.lock")) {
		out.Block = errPin.Error()
	}
	bases, e := v.bases()
	if e != nil {
		return out, e
	}
	files, e := v.walFiles()
	if e != nil {
		return out, e
	}
	for _, b := range bases {
		w, e := v.window(b, files)
		if e != nil {
			w.Problem = e.Error()
		}
		out.Windows = append(out.Windows, w)
	}
	return out, nil
}

func (l *Live) CheckRecovery(root, id string, epoch int64, drive string) (RecoveryCheck, error) {
	var empty RecoveryCheck
	if !l.busy.TryLock() {
		return empty, errBusy
	}
	defer l.busy.Unlock()
	l.recoveryProof = nil
	v, e := l.recoverySource(root)
	if e != nil {
		return empty, e
	}
	var prior RecoveryResult
	if e = loadVault(v.chain(), "latest-recovery.json", &prior); e == nil && !prior.Stopped || e != nil && !os.IsNotExist(e) {
		return empty, errPin
	}
	if !canUseDisk(drive) || recordTime(id) == "" || epoch <= 0 || epoch > time.Now().Unix() {
		return empty, errProof
	}
	release, e := v.protectRecovery()
	if e != nil {
		return empty, e
	}
	defer release()
	bases, e := v.bases()
	if e != nil {
		return empty, e
	}
	for _, b := range bases {
		if b.ID != id {
			continue
		}
		unpin, err := pinBase(v, id)
		if err != nil {
			return empty, err
		}
		defer unpin()
		if v.tools, e = checkedRecoveryTools(); e != nil {
			return empty, e
		}
		if l.job.log != nil {
			l.job.log("核对全量摘要、日志与可用空间")
		}
		p, e := v.plan(b, time.Unix(epoch, 0), dutyActor(), drive, l.job.pc.disk(drive+`:\`))
		if errors.Is(e, errSpace) && p.check.Need > 0 {
			return p.check, nil
		}
		if e != nil {
			return empty, e
		}
		l.recoveryProof = &p
		return p.check, nil
	}
	return empty, errProof
}

func driveCapacity(d string) (uint64, uint64) {
	var size, free uint64
	if !validDrive(d) || w.GetDiskFreeSpaceEx(ptr(d+`:\`), nil, &size, &free) != nil {
		return 0, 0
	}
	return size, free
}

func (l *Live) RecoverIsolated(root, token string) (result RecoveryResult, err error) {
	if !l.busy.TryLock() {
		return result, errBusy
	}
	defer l.busy.Unlock()
	plan := l.recoveryProof
	l.recoveryProof = nil
	v, e := l.recoverySource(root)
	if e != nil {
		return result, e
	}
	if plan == nil || !plan.matches(token, dutyActor(), v.cfg) {
		return result, errProof
	}
	p := *plan
	drive := p.check.Drive
	unlock, e := l.job.pc.lock()
	if e != nil {
		return result, e
	}
	defer unlock()
	message := fmt.Sprintf("仅在 %s 盘新建隔离副本，恢复到 %s 之前？预计需要 %.1f GiB。只读核实后停止，保留副本。不会切换正式库。", drive, p.target.Local().Format(time.RFC3339), float64(p.check.Need)/(1<<30))
	if !l.job.confirm(message) {
		return result, errors.New("已取消，未开始恢复")
	}
	release, e := v.protectRecovery()
	if e != nil {
		return result, e
	}
	defer release()
	var old RecoveryResult
	if e = loadVault(v.chain(), "latest-recovery.json", &old); e == nil && !old.Stopped || e != nil && !os.IsNotExist(e) {
		return result, errPin
	}
	current, e := l.recoverySource(root)
	if e != nil || !p.matches(token, dutyActor(), current.cfg) || !canUseDisk(drive) {
		return result, errProof
	}
	binding, e := localBindingFor(v.target())
	if e != nil {
		return result, e
	}
	bases, e := v.bases()
	if e != nil {
		return result, e
	}
	found := false
	for _, b := range bases {
		if b == p.base {
			found = true
		}
	}
	if !found {
		return result, errProof
	}
	unpin, err := pinBase(v, p.base.ID)
	if err != nil {
		return result, err
	}
	defer unpin()
	parent := restoreParent(drive)
	if absentLocal(parent) && newPrivateDir(parent) != nil || !vaultDir(parent) {
		return result, vaultAccess
	}
	if l.job.pc.disk(parent) < p.check.Need {
		return result, errSpace
	}
	// Re-verify the pinned distribution after the native prompt.
	tools, e := checkedRecoveryTools()
	if e != nil {
		return result, e
	}
	v.tools = tools
	audit, e := beginEvent(root, "按时间隔离恢复", "", nil)
	if e != nil {
		return result, e
	}
	defer audit.finish(&err)
	audit.Reference = p.base.ID
	if e = audit.step("临时还原"); e != nil {
		return result, e
	}
	result = RecoveryResult{ID: newID(), Drive: drive, Target: p.target.Local().Format(time.RFC3339)}
	working := filepath.Join(parent, "trial-"+result.ID)
	persist := func(s string) error {
		result.Stage = s
		if l.job.log != nil {
			l.job.log(s)
		}
		if saveVault(v.chain(), "recovery-"+result.ID+".json", result) != nil || saveVault(v.chain(), "latest-recovery.json", result) != nil {
			return eventErr
		}
		return nil
	}
	if persist("准备隔离恢复") != nil {
		return result, eventErr
	}
	result.Stopped = true
	err = v.replay(p, binding, working, &result, func(s string) error {
		// No interrupted task may be mistaken for a clean shutdown.
		stopped := result.Stopped
		result.Stopped = false
		e := persist(s)
		result.Stopped = stopped
		return e
	})
	label := "未通过，保留现场"
	if result.Verified && result.Stopped && err == nil {
		label = "已暂停核实并停止，待业务验收"
	}
	if !result.Stopped {
		label = "未确认关闭，请核对现场"
	}
	if persist(label) != nil {
		return result, eventErr
	}
	return result, err
}

func (l *Live) AcceptRecovery(root, id string, confirmed []bool) (err error) {
	if !l.busy.TryLock() {
		return errBusy
	}
	defer l.busy.Unlock()
	v, e := l.recoverySource(root)
	if e != nil {
		return e
	}
	if len(confirmed) != 3 || !confirmed[0] || !confirmed[1] || !confirmed[2] || recordTime(id) == "" {
		return errProof
	}
	release, e := v.protectRecovery()
	if e != nil {
		return e
	}
	defer release()
	var last RecoveryResult
	if loadVault(v.chain(), "latest-recovery.json", &last) != nil || last.ID != id || !last.Verified || !last.Stopped || last.Accepted {
		return errProof
	}
	if !validDrive(last.Drive) || !canUseDisk(last.Drive) {
		return errProof
	}
	parent := restoreParent(last.Drive)
	if e = v.checkTrialForAcceptance(parent, last); e != nil {
		return e
	}
	if !l.job.confirm("已人工核对该隔离副本、业务关联和后续写入？仅登记验收，不更改数据或恢复访问。") {
		return errors.New("已取消验收")
	}
	current, e := l.recoverySource(root)
	if e != nil || current.cfg != v.cfg || !canUseDisk(last.Drive) {
		return errProof
	}
	if e = current.checkTrialForAcceptance(parent, last); e != nil {
		return e
	}
	audit, e := beginEvent(root, "隔离副本验收", "", nil)
	if e != nil {
		return e
	}
	defer audit.finish(&err)
	audit.Reference = id
	if audit.step("核实验收") != nil {
		return eventErr
	}
	last.Accepted = true
	last.Stage = "已登记人工验收，未切换"
	if saveVault(v.chain(), "recovery-"+id+".json", last) != nil || saveVault(v.chain(), "latest-recovery.json", last) != nil {
		return eventErr
	}
	return nil
}
