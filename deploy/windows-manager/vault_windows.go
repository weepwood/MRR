package main

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"time"
	"unsafe"

	w "golang.org/x/sys/windows"
)

func vaultEngineFor(j planJob, cfg vaultConfig) (vaultEngine, error) {
	s := cfg.Spec
	if !s.valid() || j.home == "" || recordTime(cfg.ID) == "" {
		return vaultEngine{}, vaultAccess
	}
	root := s.Drive + `:\MRR-Vault`
	if !isWatchLocal(root) || !normalTree(filepath.Dir(root)) {
		return vaultEngine{}, vaultAccess
	}
	return vaultEngine{cfg: cfg, root: root, tools: pgTools{bin: filepath.Join(filepath.Dir(j.home), "PostgreSQL", "16", "bin")}, free: func() uint64 { return (windowsPC{}).disk(root) }}, nil
}
func localVaultTarget(s VaultSpec) bool {
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	ip, e := destination(ctx, s.Host)
	return e == nil && ip == s.Host
}
func (l *Live) ReadVault() (VaultView, error) {
	var out VaultView
	if !l.busy.TryLock() {
		return out, errBusy
	}
	defer l.busy.Unlock()
	if !l.job.pc.admin() {
		return out, vaultAccess
	}
	j, e := locatePlan(vaultMode, false)
	if e != nil || j.home == "" {
		return out, e
	}
	var cfg vaultConfig
	if e = loadVault(j.home, "vault.json", &cfg); os.IsNotExist(e) {
		return out, nil
	} else if e != nil {
		return out, e
	}
	v, e := vaultEngineFor(j, cfg)
	if e != nil {
		return VaultView{Spec: cfg.Spec, Enabled: cfg.Enabled, VaultStatus: VaultStatus{ID: cfg.ID, Warning: "磁盘不可用，请检查备份盘"}}, nil
	}
	return v.status(j.home, !cfg.Enabled || j.registered())
}
func (l *Live) VaultAction(op, id string, s VaultSpec) (VaultView, error) {
	var out VaultView
	if !l.busy.TryLock() {
		return out, errBusy
	}
	defer l.busy.Unlock()
	actor := dutyActor()
	if !l.job.pc.admin() || actor == "" {
		return out, vaultAccess
	}
	message := ""
	switch op {
	case "prepare":
		if len(s.Drive) != 1 || s.Drive[0] < 'C' || s.Drive[0] > 'Z' {
			return out, vaultAccess
		}
		root := s.Drive + `:\MRR-Vault`
		if !isWatchLocal(root) || !normalTree(filepath.Dir(root)) {
			return out, vaultAccess
		}
		if !l.job.confirm("在这台异机备份电脑上准备受限目录 " + root + "？仅供管理员与 SYSTEM 访问。不改已有目录权限，不会连接数据库。") {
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
		if !s.valid() || !localVaultTarget(s) {
			return out, errors.New("请在独立备份电脑使用另一台服务器的内网 IPv4、有效端口、库名和本机固定盘")
		}
		target := fmt.Sprintf("%s:%s/%s", s.Host, s.Port, s.Database)
		if op == "check" {
			l.vaultProof = vaultConfig{}
			message = "只读检查 " + target + " ？将通过专用账号和 TLS 核对 PG16 主库身份、容量和复制设置。不会发起全量或接收日志。"
		} else {
			proof := l.vaultProof
			age := time.Since(l.vaultAt)
			if proof.Spec != s || age < 0 || age > 5*time.Minute {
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
	if !l.job.confirm(message) {
		return out, errors.New("操作已取消")
	}
	j, e := locatePlan(vaultMode, op == "check")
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
		if !old.Enabled || old.ID != id {
			return out, errors.New("备份计划已变更，请刷新")
		}
		if op == "disable" {
			old.Enabled = false
			if saveVault(j.home, "vault.json", old) != nil {
				return out, vaultAccess
			}
			if saveVault(j.home, "stop-"+newID()+".json", PlanEvent{time.Now().Format(time.DateTime), "已停用异机保护", actor}) != nil {
				return out, errors.New("授权已撤销，请核实停用记录和残留任务")
			}
			if !ownedJob(j.name, j.mode, j.exe()) {
				return out, errors.New("已撤销授权，任务归属不符，未删除任务")
			}
			if _, e = scheduler("/Delete", "/TN", j.name, "/F"); e != nil {
				return out, errors.New("已撤销授权，请检查残留计划任务")
			}
			return VaultView{Spec: old.Spec}, nil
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
	cfg := vaultConfig{Spec: s, ID: newID(), Actor: actor}
	if op == "enable" {
		cfg = l.vaultProof
		l.vaultProof = vaultConfig{}
	}
	v, e := vaultEngineFor(j, cfg)
	if e != nil {
		return out, e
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
	if putWatchBinary(j.home) != nil || v.initChain() != nil || v.record("已授权异机全量及 WAL", v.cfg.Actor) != nil {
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
	if loadVault(j.home, "vault.json", &cfg) != nil || !cfg.Enabled || !j.registered() || !localVaultTarget(cfg.Spec) || !vaultJobScope() {
		return vaultAccess
	}
	v, e := vaultEngineFor(j, cfg)
	if e != nil {
		return e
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
	return v.monitor(j.home, func() bool { return v.authorized(j.home) && localVaultTarget(cfg.Spec) }, notify)
}
