package main

import (
	"context"
	"errors"
	"os"
	"time"
)

type VaultCopy struct {
	Time  string `json:"time"`
	Bytes int64  `json:"bytes"`
	ID    string `json:"id"`
}
type VaultStatus struct {
	ID       string      `json:"id"`
	Beat     string      `json:"beat"`
	Message  string      `json:"message"`
	Warning  string      `json:"warning"`
	Problem  string      `json:"problem"`
	LastTry  string      `json:"lastTry"`
	Request  string      `json:"request"`
	Stream   bool        `json:"stream"`
	Covered  bool        `json:"covered"`
	Running  bool        `json:"running"`
	Lag      uint64      `json:"lag"`
	Free     uint64      `json:"free"`
	Segments int         `json:"segments"`
	Copies   []VaultCopy `json:"copies"`
}
type VaultView struct {
	Attached    bool   `json:"attached"`
	StorageNote string `json:"storageNote"`
	VaultStatus
	Spec          VaultSpec `json:"spec"`
	Enabled       bool      `json:"enabled"`
	Prepared      bool      `json:"prepared"`
	Ready         bool      `json:"ready"`
	Next          string    `json:"next"`
	DatabaseBytes uint64    `json:"databaseBytes"`
}
type segmentStamp struct {
	size     int64
	modified int64
}
type vaultRequest struct{ Chain, ID, Actor string }

func (v vaultEngine) snapshot(s *VaultStatus, p vaultProbe, checked map[uint64]segmentStamp) error {
	s.Stream = p.Stream
	s.Lag = p.Lag
	s.Covered = false
	s.Free = v.free()
	if s.Free < reserve {
		return vaultSpace
	}
	// Never race the rename of a sealed group during retirement.
	if s.Running {
		if !p.Stream {
			return errors.New("未核实持续接收，请检查复制连接")
		}
		return nil
	}
	rows, e := v.bases()
	if e != nil {
		return e
	}
	s.Copies = nil
	for _, b := range rows[:min(len(rows), 12)] {
		s.Copies = append(s.Copies, VaultCopy{recordTime(b.ID), b.Bytes, b.ID})
	}
	files, e := v.walFiles()
	if e != nil {
		return e
	}
	s.Segments = len(files)
	if !p.Stream {
		return errors.New("WAL 尚未确认写入，正在复查")
	}
	if len(rows) > 0 {
		// Check completed segments once per receiver session, and again
		// when their size or modification time changes. Bound catch-up work
		// per heartbeat after a restart. Retention performs its own full pass.
		for n := range checked {
			if n <= rows[0].Last || files[n] == "" {
				delete(checked, n)
			}
		}
		until := time.Now().Add(4 * time.Second)
		for n, file := range files {
			if n <= rows[0].Last {
				continue
			}
			fi, err := os.Lstat(file)
			if err != nil || !fi.Mode().IsRegular() {
				return vaultInvalid
			}
			stamp := segmentStamp{fi.Size(), fi.ModTime().UnixNano()}
			if old, ok := checked[n]; ok && old == stamp {
				continue
			}
			if time.Now().After(until) {
				return errors.New("正在复核已有的压缩日志，连续性待核实")
			}
			if _, e := v.checkLog(file, n); e != nil {
				return errors.New("日志段校验未通过，请核实备份盘和可用的恢复起点")
			}
			checked[n] = stamp
		}
		s.Covered = v.coveredFiles(rows[0], p, files)
		if !s.Covered {
			return errors.New("WAL 有积压或缺段，请复查，持续缺段时需重建全量起点")
		}
	}
	return nil
}

func (v vaultEngine) backupCycle(ctx context.Context, fast bool) (string, error) {
	b, e := v.full(ctx, fast)
	if e != nil {
		return "", e
	}
	if v.cfg.Spec.Keep == 0 {
		return "全量已校验，旧组全部保留", nil
	}
	n, e := v.prune(ctx, b)
	if e != nil {
		return "", errors.New("新全量已校验，旧组清理未完成，请核实空间、文件和日志连续性")
	}
	if n > 0 {
		return "新全量已校验，已清理超出数量的旧组及过期 WAL", nil
	}
	return "全量已校验，未超过保留数量", nil
}
func (v vaultEngine) monitor(home string, authorized func() bool, notify func()) error {
	var s VaultStatus
	if e := loadVault(home, "heartbeat.json", &s); e != nil && !os.IsNotExist(e) {
		return e
	}
	if s.ID != v.cfg.ID {
		s = VaultStatus{ID: v.cfg.ID, Message: "已授权，等待接收 WAL"}
	}
	if s.Running {
		s.Running = false
		s.Problem = "上次全量未正常收尾，请核实备份目录后手动重试"
	}
	s.Stream = false
	s.Covered = false
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	// The worker owns the heartbeat. Only the GUI writes authorization.
	go func() {
		t := time.NewTicker(2 * time.Second)
		defer t.Stop()
		for {
			select {
			case <-ctx.Done():
				return
			case <-t.C:
				if !authorized() {
					cancel()
					return
				}
			}
		}
	}()
	report := func() error {
		if ctx.Err() != nil || !authorized() {
			return vaultAccess
		}
		s.Beat = time.Now().Format(time.DateTime)
		return saveVault(home, "heartbeat.json", s)
	}
	fail := func(e error) error {
		s.Stream = false
		s.Covered = false
		s.Warning = e.Error()
		if report() == nil {
			notify()
		}
		return e
	}
	if !authorized() {
		return vaultAccess
	}
	if v.free() < reserve {
		return fail(vaultSpace)
	}
	if _, e := v.inspect(ctx, false); e != nil {
		return fail(e)
	}
	done, e := v.receive(ctx)
	if e != nil {
		return fail(e)
	}
	s.Warning = ""
	if report() != nil {
		return vaultAccess
	}
	type completed struct {
		msg string
		err error
	}
	var finishing chan completed

	tick := time.NewTimer(time.Second)
	defer tick.Stop()
	start := time.Now()
	checked := make(map[uint64]segmentStamp)
	for {
		select {
		case <-ctx.Done():
			return nil
		case <-done:
			if ctx.Err() != nil {
				return nil
			}
			return fail(errors.New("WAL 接收已断开，等待任务重试。若主库已回收所需日志，请停用后重新启用"))
		case res := <-finishing:

			finishing = nil
			s.Running = false
			if res.err != nil {
				s.Problem = res.err.Error()
				notify()
			} else {
				s.Message = res.msg
				s.Problem = ""
			}
			if report() != nil {
				return vaultAccess
			}
			tick.Reset(time.Millisecond)
		case now := <-tick.C:
			if ctx.Err() != nil || !authorized() {
				return nil
			}
			p, e := v.probe(ctx, false, false)
			if e != nil {
				return fail(e)
			}
			s.Warning = ""
			if e = v.snapshot(&s, p, checked); e != nil {
				if e == vaultSpace || e == vaultAccess || e == vaultInvalid {
					return fail(e)
				}
				s.Warning = e.Error()
				if time.Since(start) > 2*time.Minute {
					notify()
				}
			}
			var request vaultRequest
			err := loadVault(home, "request.json", &request)
			if err != nil && !os.IsNotExist(err) {
				return fail(vaultAccess)
			}
			manual := request.Chain == s.ID && recordTime(request.ID) != "" && request.ID != s.Request
			scheduled := v.cfg.Spec.due(now, s.LastTry)
			first := len(s.Copies) == 0 && s.LastTry == ""
			if finishing == nil && p.Stream && (first || scheduled || manual) {
				s.LastTry = now.Format(time.DateOnly)
				if manual {
					s.Request = request.ID
				}
				s.Running = true
				s.Message = "正在接收压缩全量并核验清单"
				s.Problem = ""
				if report() != nil {
					return vaultAccess
				}

				finishing = make(chan completed, 1)
				go func(result chan<- completed) {
					work, stop := context.WithTimeout(ctx, 18*time.Hour)
					defer stop()
					msg, e := v.backupCycle(work, false)
					result <- completed{msg, e}
				}(finishing)
			}
			if !s.Running && len(s.Copies) > 0 && elapsed(now, s.Copies[0].Time) > 170*time.Hour && s.Warning == "" {
				s.Warning = "最近全量已超过 7 天 2 小时，请核实计划并尽快补做全量"
				notify()
			}
			if report() != nil {
				return vaultAccess
			}
			if !p.Stream && time.Since(start) < time.Minute {
				tick.Reset(4 * time.Second)
			} else {
				tick.Reset(30 * time.Second)
			}
		}
	}
}

func (v vaultEngine) authorized(home string) bool {
	var cfg vaultConfig
	return loadVault(home, "vault.json", &cfg) == nil && cfg.Enabled && cfg == v.cfg && vaultDir(v.chain()) && vaultDir(v.walDir()) && v.local() == nil
}
func (v vaultEngine) record(action, actor string) error {
	return saveVault(v.chain(), "event-"+newID()+".json", PlanEvent{time.Now().Format(time.DateTime), action, actor})
}
func (v vaultEngine) status(home string, registered bool) (VaultView, error) {
	view := VaultView{Spec: v.cfg.Spec, Enabled: v.cfg.Enabled, Prepared: vaultDir(v.root)}
	if !view.Enabled {
		return view, nil
	}
	view.Next = view.Spec.rule().next(time.Now()).Format(time.DateTime)
	var s VaultStatus
	if e := loadVault(home, "heartbeat.json", &s); e != nil && !os.IsNotExist(e) {
		return view, e
	}
	if s.ID == v.cfg.ID {
		view.VaultStatus = s
	} else {
		view.Message = "等待后台任务启动"
	}
	view.ID = v.cfg.ID
	view.Free = v.free()
	switch {
	case !registered:
		view.Warning = "计划任务缺失、已禁用或归属不符，请核实任务计划程序"
	case !v.authorized(home):
		view.Warning = "受限目录或授权文件已变化，请人工核实"
	case elapsed(time.Now(), or(view.Beat, v.cfg.Started)) > 2*time.Minute:
		view.Warning = "超过两分钟无新心跳，请核实备份机和计划任务"
	default:
		return view, nil
	}
	view.Stream = false
	view.Covered = false
	view.Running = false
	return view, nil
}
