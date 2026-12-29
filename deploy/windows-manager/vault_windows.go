package main

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"time"
	"unsafe"

	w "golang.org/x/sys/windows"
)

func vaultEngineFor(j planJob, cfg vaultConfig) (vaultEngine, error) {
	s := cfg.Spec
	if !vaultAllowed(j.mode, cfg) || j.home == "" || recordTime(cfg.ID) == "" {
		return vaultEngine{}, vaultAccess
	}
	root := s.Drive + vaultFolder(j.mode)
	if !isWatchLocal(root) || !normalTree(filepath.Dir(root)) {
		return vaultEngine{}, vaultAccess
	}
	return vaultEngine{cfg: cfg, root: root, tools: pgTools{bin: pgBin(filepath.Dir(j.home))}, free: func() uint64 { return (windowsPC{}).disk(root) }}, nil
}
func localVaultTarget(s VaultSpec) bool {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	ip, e := destination(ctx, s.Host)
	return e == nil && ip == s.Host
}
func (l *Live) ReadVault() (VaultView, error)                 { return l.readVault(vaultMode, "") }
func (l *Live) ReadLocalVault(root string) (VaultView, error) { return l.readVault(localMode, root) }
func (l *Live) readVault(mode, root string) (VaultView, error) {
	var out VaultView
	if !l.busy.TryLock() {
		return out, errBusy
	}
	defer l.busy.Unlock()
	if !l.job.pc.admin() {
		return out, vaultAccess
	}
	if mode == localMode && !same(root, l.job.root) {
		return out, pgRefused
	}
	if mode == localMode {
		root = l.job.root
		if db, err := localTarget(root); err == nil {
			if b, err := localBindingFor(db); err == nil {
				out.Attached = true
				out.Spec = VaultSpec{Host: localDB, Database: db.db, Port: db.port, Clock: "02:00", Weekday: 7, Drive: recommendVolume(b.Volume)}
			}
		}
	}
	j, e := locatePlan(mode, false)
	if e != nil || j.home == "" {
		return out, e
	}
	var cfg vaultConfig
	if e = loadVault(j.home, "vault.json", &cfg); os.IsNotExist(e) {
		return out, nil
	} else if e != nil {
		return out, e
	}
	if cfg.Instance != root {
		return out, pgRefused
	}
	if mode == localMode && !cfg.Enabled {
		return out, nil
	}
	v, e := vaultEngineFor(j, cfg)
	if e != nil {
		return VaultView{Spec: cfg.Spec, Enabled: cfg.Enabled, VaultStatus: VaultStatus{ID: cfg.ID, Warning: "请检查实例归属、数据库配置和备份盘"}}, nil
	}
	view, e := v.status(j.home, !cfg.Enabled || j.registered())
	if mode == localMode {
		view.Attached = out.Attached
	}
	return view, e
}
func (l *Live) VaultAction(op, id string, s VaultSpec) (VaultView, error) {
	return l.vaultAction(vaultMode, "", op, id, s)
}
func (l *Live) LocalVaultAction(root, op, id string, s VaultSpec) (VaultView, error) {
	return l.vaultAction(localMode, root, op, id, s)
}
func (l *Live) vaultAction(mode, instance, op, id string, s VaultSpec) (VaultView, error) {
	var out VaultView
	if !l.busy.TryLock() {
		return out, errBusy
	}
	defer l.busy.Unlock()
	actor := dutyActor()
	if !l.job.pc.admin() || actor == "" {
		return out, vaultAccess
	}
	kind := "异机"
	local := mode == localMode
	var binding localBinding
	if local {
		kind = "本机"
		if !same(instance, l.job.root) {
			return out, pgRefused
		}
		instance = l.job.root
		if op != "disable" {
			if !l.job.editAllowed() {
				return out, pgRefused
			}
			db, e := localTarget(instance)
			if e != nil {
				return out, e
			}
			if binding, e = localBindingFor(db); e != nil {
				return out, errors.New("请先在配置 → 数据库管理中完成本机检查和授权")
			}
			if op == "check" || op == "enable" {
				if s.Host != localDB || s.Port != db.port || s.Database != db.db || !localSpec(s) {
					return out, pgRefused
				}
				if _, ok := pgListener(s.Port); !ok {
					return out, pgRefused
				}
			}
		}
	}
	message := ""
	switch op {
	case "prepare":
		if len(s.Drive) != 1 || s.Drive[0] < 'C' || s.Drive[0] > 'Z' {
			return out, vaultAccess
		}
		root := s.Drive + vaultFolder(mode)
		if !isWatchLocal(root) || !normalTree(filepath.Dir(root)) {
			return out, vaultAccess
		}
		if !l.job.confirm("在" + kind + "准备受限目录 " + root + "？仅供管理员与 SYSTEM 访问。不改已有目录权限，不会连接数据库。") {
			return out, errors.New("操作已取消")
		}
		if _, e := os.Lstat(root); os.IsNotExist(e) {
			if newPrivateDir(root) != nil {
				return out, vaultAccess
			}
		}
		if !vaultDir(root) {
			return out, vaultAccess
		}
		out.Prepared = true
		out.Free = l.job.pc.disk(root)
		return out, nil
	case "check", "enable":
		if !local && (!s.valid() || !localVaultTarget(s)) {
			return out, errors.New("请在独立备份电脑使用另一台服务器的内网 IPv4、有效端口、库名和本机固定盘")
		}
		target := fmt.Sprintf("%s:%s/%s", s.Host, s.Port, s.Database)
		if op == "check" {
			l.vaultProof = vaultConfig{}
			message = "只读检查 " + target + " ？将通过专用账号和 TLS 核对 PG16 主库身份、容量和复制设置。不会发起全量或接收日志。"
		} else {
			proof := l.vaultProof
			age := time.Since(l.vaultAt)
			if proof.Instance != instance || proof.Spec != s || age < 0 || age > 5*time.Minute {
				return out, errors.New("请先检查同一套配置，并在五分钟内启用")
			}
			keep := "所有归档均保留。"
			if s.Keep > 0 {
				keep = fmt.Sprintf("仅本次计划滚动保留 %d 份全量。核实剩余全量与连续日志后，永久清理过期全量及不再需要的旧 WAL。", s.Keep)
			}
			message = fmt.Sprintf("从 %s 接收整个集群的物理备份？\n集群 %s · 目标 %s:\\MRR-Vault\n立即开始首份全量，之后%s接收全量，持续接收 WAL。\n%s\n数据库文件和配置含敏感数据，请确认是获准的专用集群、已加密的独立磁盘且有独立副本。将复制此 EXE 并注册可见的 SYSTEM 任务 MRR-Manager-Vault。", target, proof.System, s.Drive, s.rule().label(), keep)
		}
	case "full":
		message = "在本备份机立即补做一次全量？会占用网络和磁盘，并按已确认的保留规则清理过期备份。"
	case "disable":
		message = "停止本机持续接收和全量任务？已有文件全部保留。重新启用会建立独立备份组，旧组不再自动清理。"
	default:
		return out, vaultAccess
	}
	if local {
		if op == "check" {
			message += "\n同时准备受限目录 " + s.Drive + vaultFolder(mode) + "。"
		}
		message = strings.ReplaceAll(message, "MRR-Manager-Vault", "MRR-Manager-LocalWAL")
		message = strings.ReplaceAll(message, "MRR-Vault", "MRR-LocalVault")
		message = strings.ReplaceAll(message, "专用账号和 TLS", "本机专用账号")
		if op == "enable" {
			message += "\n" + volumeNote(binding.Volume, s.Drive)
			message += "\n这是本机备份，无法防范整机损坏。请确认另有离线副本。"
		}
	}
	if !l.job.confirm(message) {
		return out, errors.New("操作已取消")
	}
	j, e := locatePlan(mode, op == "check")
	if e != nil || j.home == "" {
		return out, vaultAccess
	}
	unlock, e := j.lock()
	if e != nil {
		return out, e
	}
	defer unlock()
	var old vaultConfig
	if e = loadVault(j.home, "vault.json", &old); e != nil && !os.IsNotExist(e) {
		return out, e
	}
	if op == "disable" || op == "full" {
		if old.Instance != instance || !old.Enabled || old.ID != id {
			return out, errors.New("备份计划已变更，请刷新")
		}
		if op == "disable" {
			old.Enabled = false
			if saveVault(j.home, "vault.json", old) != nil {
				return out, vaultAccess
			}
			if saveVault(j.home, "stop-"+newID()+".json", PlanEvent{time.Now().Format(time.DateTime), "已停用" + kind + "保护", actor}) != nil {
				return out, errors.New("授权已撤销，请核实停用记录和残留任务")
			}
			if !ownedJob(j.name, j.mode, j.exe()) {
				return out, errors.New("已撤销授权，任务归属不符，未删除任务")
			}
			if _, e = scheduler("/Delete", "/TN", j.name, "/F"); e != nil {
				return out, errors.New("已撤销授权，请检查残留计划任务")
			}
			return VaultView{Spec: old.Spec, Attached: local}, nil
		}
		v, e := vaultEngineFor(j, old)
		if e != nil || !v.authorized(j.home) || !j.registered() {
			return out, vaultAccess
		}
		view, e := v.status(j.home, true)
		if e != nil || view.Running || !view.Stream {
			return out, errors.New("先确认日志正在接收，且没有正在执行的全量")
		}
		if v.record("已请求补做全量", actor) != nil || saveVault(j.home, "request.json", vaultRequest{old.ID, newID(), actor}) != nil {
			return out, vaultAccess
		}
		return view, nil
	}
	if old.Enabled {
		return out, errors.New("已有活动授权，请先刷新核对")
	}
	cfg := vaultConfig{Spec: s, ID: newID(), Actor: actor, Instance: instance}
	if local {
		cfg.System = binding.System
	}
	if op == "enable" {
		cfg = l.vaultProof
		l.vaultProof = vaultConfig{}
	}
	v, e := vaultEngineFor(j, cfg)
	if e != nil {
		return out, e
	}
	if local && op == "check" && absentLocal(v.root) {
		if !fixedNTFS(v.root) || newPrivateDir(v.root) != nil {
			return out, vaultAccess
		}
	}
	if local {
		out.Attached = true
		out.StorageNote = volumeNote(binding.Volume, s.Drive)
		if _, ok := pgListener(s.Port); !ok {
			return out, pgRefused
		}
		if e = v.tools.identifyStream(v.target(), binding.System); e != nil {
			return out, e
		}
		if !fixedNTFS(v.root) {
			return out, vaultAccess
		}
		if _, ok := pgListener(s.Port); !ok {
			return out, pgRefused
		}
	}
	if e = v.prepare(); e != nil {
		return out, e
	}
	if op == "enable" && v.cfg.CA != cfg.CA {
		return out, vaultChanged
	}
	p, e := v.inspect(context.Background(), op == "check")
	if e != nil {
		return out, e
	}
	if v.free() < p.Bytes+reserve {
		return out, vaultSpace
	}
	if op == "check" {
		l.vaultProof = v.cfg
		l.vaultAt = time.Now()
		out.Spec = s
		out.Ready = true
		out.Prepared = true
		out.DatabaseBytes = p.Bytes
		out.Free = v.free()
		return out, nil
	}
	v.cfg.Enabled = true
	v.cfg.Started = time.Now().Format(time.DateTime)
	if e = j.startVault(v); e != nil {
		return out, e
	}
	return v.status(j.home, true)
}

func (j planJob) startVault(v vaultEngine) error {
	if _, e := scheduler("/Query", "/TN", j.name, "/XML"); e == nil {
		return errors.New("同名任务已存在，请先核实，未覆盖")
	}
	if putWatchBinary(j.home) != nil || v.initChain() != nil || v.record("已授权全量及 WAL", v.cfg.Actor) != nil {
		return vaultAccess
	}
	file := filepath.Join(j.home, "task-"+newID()+".xml")
	if writeNew(file, string(plannedXML(j.exe(), j.mode, time.Now().Add(30*time.Second), false, "PT1M", "PT0S"))) != nil {
		return vaultAccess
	}
	defer os.Remove(file)
	if _, e := scheduler("/Create", "/TN", j.name, "/XML", file); e != nil {
		return errors.New("计划创建失败，请核实本机策略")
	}
	if !j.registered() || saveVault(j.home, "vault.json", v.cfg) != nil {
		if ownedJob(j.name, j.mode, j.exe()) {
			_, _ = scheduler("/Delete", "/TN", j.name, "/F")
		}
		return vaultAccess
	}
	// The one-minute trigger also starts the worker if /Run was unavailable.
	_, _ = scheduler("/Run", "/TN", j.name)
	return nil
}

// Keep the handle in this process for its entire lifetime. On exit the OS
// closes it, killing any outstanding receiver or basebackup child.
func vaultJobScope() bool {
	h, e := w.CreateJobObject(nil, nil)
	if e != nil {
		return false
	}
	var limits w.JOBOBJECT_EXTENDED_LIMIT_INFORMATION
	limits.BasicLimitInformation.LimitFlags = w.JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE
	if _, e = w.SetInformationJobObject(h, w.JobObjectExtendedLimitInformation, uintptr(unsafe.Pointer(&limits)), uint32(unsafe.Sizeof(limits))); e != nil || w.AssignProcessToJobObject(h, w.CurrentProcess()) != nil {
		w.CloseHandle(h)
		return false
	}
	return true
}
func (j planJob) runVault() error {
	worker := j
	worker.name += "-worker"
	unlock, e := worker.lock()
	if e != nil {
		return e
	}
	defer unlock()
	var cfg vaultConfig
	if loadVault(j.home, "vault.json", &cfg) != nil || !cfg.Enabled || !j.registered() || !vaultAllowed(j.mode, cfg) || !vaultJobScope() {
		return vaultAccess
	}
	v, e := vaultEngineFor(j, cfg)
	if e != nil {
		return e
	}
	if j.mode == localMode {
		if _, ok := pgListener(cfg.Spec.Port); !ok {
			return pgRefused
		}
	}
	notify := func() {
		var last string
		if loadVault(j.home, "reminder.json", &last) == nil && elapsed(time.Now(), last) < 30*time.Minute {
			return
		}
		if who, _ := notifyDuty(); who != "" {
			_ = saveVault(j.home, "reminder.json", time.Now().Format(time.DateTime))
		}
	}
	return v.monitor(j.home, func() bool { return v.authorized(j.home) && vaultAllowed(j.mode, cfg) }, notify)
}

func vaultFolder(mode string) string {
	if mode == localMode {
		return `:\MRR-LocalVault`
	}
	return `:\MRR-Vault`
}
func vaultAllowed(mode string, cfg vaultConfig) bool {
	if mode == vaultMode {
		return cfg.Instance == "" && cfg.Spec.valid() && localVaultTarget(cfg.Spec)
	}
	if mode != localMode || !localSpec(cfg.Spec) || !localPath(cfg.Instance) {
		return false
	}
	db, e := localTarget(cfg.Instance)
	if e != nil || db.port != cfg.Spec.Port || db.db != cfg.Spec.Database {
		return false
	}
	b, e := localBindingFor(db)
	return e == nil && b.System == cfg.System
}
