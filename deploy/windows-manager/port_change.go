package main

import (
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
)

const changePortAction = "更换端口"
const restorePortAction = "恢复原端口"
const portMarker = "manager-port-active.json"

var errListenerOwner = errors.New("未核实三个端口的监听范围与 MRR 进程归属，请检查服务和监听端口")
var portPending = errors.New("端口切换尚未验收，请先核实并恢复访问，或还原原端口")
var portDrift = errors.New("端口关联文件、服务或版本与确认时不一致，未覆盖，请核对配置与受限备份")
var portPaths = [...]string{prodFile, nginxFile, "ops/mrrctl.ps1", "ops/nginxctl.ps1", "ops/mrr-manager.ps1"}

type portFiles [len(portPaths)]string
type portRecord struct {
	ID, Version, Commit, Original string
	From, To                      portPlan
	Before                        portFiles
}

func (p portPlan) fields() map[string]string {
	v := map[string]string{}
	for i, k := range portKeys {
		v[k] = p[i]
	}
	return v
}
func planOf(c configuration) portPlan { return portPlan{c.web, c.app, c.management} }
func strictPlan(v map[string]string) (portPlan, error) {
	if len(v) != 3 || v[portKeys[0]] == "" {
		return portPlan{}, errors.New("需要完整的三个端口")
	}
	return installPorts(v)
}
func activePortRecord(root string) bool {
	_, e := os.Lstat(filepath.Join(root, "secrets", portMarker))
	return !os.IsNotExist(e)
}
func clearPortRecord(root string) error {
	if os.Remove(filepath.Join(root, "secrets", portMarker)) != nil {
		return errors.New("状态标记未清除，请核对实际入口，勿重复提交")
	}
	return nil
}
func readPortFiles(root string) (portFiles, error) {
	var f portFiles
	if !safeLayout(root) {
		return f, portDrift
	}
	for i, path := range portPaths {
		raw, e := readRegular(filepath.Join(root, path), 1<<20)
		if e != nil {
			return f, fmt.Errorf("无法核实 %s，请先核对标准安装文件", filepath.Base(path))
		}
		f[i] = raw
	}
	return f, nil
}
func (r portRecord) target() (portFiles, error) {
	var f portFiles
	if _, e := strictPlan(r.From.fields()); e != nil {
		return f, portDrift
	}
	if _, e := strictPlan(r.To.fields()); e != nil || r.To == r.From {
		return f, portDrift
	}
	var err error
	if f[0], err = r.To.productionFrom(r.Before[0], values{}, r.From); err != nil {
		return f, errors.New("后台端口、绑定地址或前端健康地址不符合标准配置")
	}
	if f[1], err = r.To.gatewayFrom(r.Before[1], r.From); err != nil {
		return f, errors.New("网关包含非标准监听或转发规则，已保留原配置")
	}
	for i := 2; i < len(f); i++ {
		if f[i], err = r.To.toolFrom(r.Before[i], filepath.Base(portPaths[i]), r.From); err != nil {
			return f, err
		}
	}
	return f, nil
}
func (r portRecord) backup(root string) error {
	d, e := protectedDir(root)
	if e != nil || activePortRecord(root) {
		return portPending
	}
	b, e := json.Marshal(r)
	if e != nil || len(b) > 12<<20 {
		return portDrift
	}
	if e = writeNew(filepath.Join(d, "manager-ports-"+r.ID+".json"), string(b)); e != nil {
		return e
	}
	return nil
}
func (r portRecord) activate(root string) error {
	d, e := protectedDir(root)
	if e != nil {
		return e
	}
	data, _ := json.Marshal(r)
	stamp, _ := json.Marshal(backupStamp{r.ID, fmt.Sprintf("%x", sha256.Sum256(data))})
	if e = writeNew(filepath.Join(d, portMarker), string(stamp)); e != nil {
		return e
	}
	b, e := loadPortRecord(root)
	if e != nil || b != r {
		return portDrift
	}
	return nil
}
func loadPortRecord(root string) (portRecord, error) {
	var r portRecord
	var id backupStamp
	dir, e := protectedDir(root)
	if e != nil {
		return r, e
	}
	marker := filepath.Join(dir, portMarker)
	b, e := readRegular(marker, 512)
	if e != nil || !privatePath(marker, false) || json.Unmarshal([]byte(b), &id) != nil || recordTime(id.ID) == "" {
		return r, portDrift
	}
	file := filepath.Join(dir, "manager-ports-"+id.ID+".json")
	raw, e := readRegular(file, 12<<20)
	if e != nil || !privatePath(file, false) || fmt.Sprintf("%x", sha256.Sum256([]byte(raw))) != id.Checksum || json.Unmarshal([]byte(raw), &r) != nil || r.ID != id.ID {
		return r, portDrift
	}
	_, e = r.target()
	return r, e
}

// Each file must match the exact original or its generated replacement. This
// permits recovery after interruption between atomic replacements, never after
// an unrelated edit. Secrets are fingerprinted but not copied or rewritten.
func (r portRecord) observe(root string, m manifest) (portFiles, error) {
	now, e := readPortFiles(root)
	if e != nil || !m.valid() || m.Version != r.Version || m.Commit != r.Commit {
		return now, portDrift
	}
	after, e := r.target()
	if e != nil {
		return now, e
	}
	for i, s := range now {
		if s != r.Before[i] && s != after[i] {
			return now, portDrift
		}
	}
	pair, e := readPair(root)
	if e != nil || pair.prod != now[0] {
		return now, portDrift
	}
	pair.prod = r.Before[0]
	if fingerprint(pair) != r.Original {
		return now, portDrift
	}
	review, e := readEvidence(root)
	if e != nil || pendingState(root) != "" || review.ID == "" && reviewMissing(root) {
		return now, portDrift
	}
	pair.prod = after[0]
	if review.ID != "" && (review.State != "accepted" || review.Digest != r.Original && review.Digest != fingerprint(pair)) {
		return now, portDrift
	}
	return now, nil
}
func validatePortSet(root string, m manifest) error {
	r, e := loadPortRecord(root)
	if e != nil {
		return e
	}
	now, e := r.observe(root, m)
	target, _ := r.target()
	if e != nil || now != target && now != r.Before || reviewBlocked(root) {
		return portDrift
	}
	return nil
}
func (t task) portReady(s snapshot) error {
	if !t.editAllowed() || !s.belongs() || !safeLayout(t.root) || !s.current.valid() || s.linkError != "" {
		return errors.New("请用管理员权限载入已安装实例并核实版本和服务归属")
	}
	if !s.stopped() && !s.running() {
		return errors.New("请先在故障恢复核对两项服务，两项须同时正常运行或均已停止")
	}
	if s.running() {
		if !t.pc.portsOwned(s) {
			return errListenerOwner
		}
		return t.ready(s, stop)
	}
	return t.ready(s, start)
}
func (t task) planChange(s snapshot, base, next portPlan) (portRecord, error) {
	var r portRecord
	if e := t.portReady(s); e != nil {
		return r, e
	}
	if activePortRecord(t.root) {
		return r, portPending
	}
	if pendingState(t.root) != "" || reviewBlocked(t.root) {
		return r, errors.New("请先重启并验收已有配置变更")
	}
	if base != planOf(s.config) {
		return r, errors.New("当前端口已变化，请刷新")
	}
	if base == next {
		return r, errors.New("请至少修改一个端口")
	}
	pair, e := readPair(t.root)
	if e != nil {
		return r, e
	}
	files, e := readPortFiles(t.root)
	if e != nil {
		return r, e
	}
	if pair.prod != files[0] {
		return r, portDrift
	}
	r = portRecord{newID(), s.current.Version, s.current.Commit, fingerprint(pair), base, next, files}
	_, e = r.target()
	return r, e
}
func (l *Live) CheckPortChange(root string, base, input map[string]string) ([]PortFinding, error) {
	if !l.busy.TryLock() {
		return nil, errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	if !same(root, t.root) || !t.editAllowed() {
		return nil, errors.New("需管理员权限和已安装实例")
	}
	old, e := strictPlan(base)
	if e != nil {
		return nil, e
	}
	p, e := strictPlan(input)
	if e != nil {
		return nil, e
	}
	s := inspect(t.pc, t.root)
	if e = t.portReady(s); e != nil {
		return nil, e
	}
	if planOf(s.config) != old {
		return nil, portDrift
	}
	if activePortRecord(root) {
		return nil, portPending
	}
	if p != old {
		if _, e = t.planChange(s, old, p); e != nil {
			return nil, e
		}
	}
	if s.running() {
		return p.checkAgainst(t.pc, old), nil
	}
	return p.check(t.pc), nil
}

func (t task) portWrite(r portRecord, expected, target portFiles) error {
	guard := func() error {
		if !t.editAllowed() || t.pc.service(backend).state != stopped || t.pc.service(gateway).state != stopped || readConfig(t.root).maintenance != "开启" {
			return portDrift
		}
		m, e := installed(t.root)
		if e != nil {
			return portDrift
		}
		current, e := r.observe(t.root, m)
		if e != nil || current != expected {
			return portDrift
		}
		backup, e := loadPortRecord(t.root)
		if e != nil || backup != r {
			return portDrift
		}
		return nil
	}
	for i, rel := range portPaths {
		if expected[i] == target[i] {
			continue
		}
		if e := guard(); e != nil {
			return e
		}
		path := filepath.Join(t.root, rel)
		if !exactFile(path, expected[i]) || storeRecord(filepath.Dir(path), filepath.Base(path), target[i]) != nil {
			return errors.New("写入失败，保持停机维护，请从「更换端口」还原原端口")
		}
		expected[i] = target[i]
	}
	if e := guard(); e != nil {
		return e
	}
	// Ordinary configuration acceptance covers editable keys only. Preserve it
	// solely when every unrelated byte and the protected credentials still match.
	review, e := readEvidence(t.root)
	if e != nil {
		return e
	}
	if review.ID != "" {
		pair, e := readPair(t.root)
		if e != nil || pair.prod != target[0] {
			return portDrift
		}
		review.Digest = fingerprint(pair)
		if e = review.save(t.root); e != nil {
			return e
		}
	}
	return guard()
}
func (l *Live) ChangePorts(root string, base, input map[string]string, restoreID string) (msg string, err error) {
	if !l.busy.TryLock() {
		return "", errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	if !same(root, t.root) || !t.editAllowed() {
		return "", errors.New("需管理员权限和已安装实例")
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return "", e
	}
	defer unlock()
	s := inspect(t.pc, t.root)
	var r portRecord
	restoring := restoreID != ""
	action := changePortAction
	old := planOf(s.config)
	if restoring {
		action = restorePortAction
		if len(base)+len(input) != 0 || recordTime(restoreID) == "" {
			return "", portDrift
		}
		r, e = loadPortRecord(t.root)
		if e != nil || r.ID != restoreID {
			return "", portDrift
		}
		// A stopped, interrupted write may contain a mix of the two known
		// file sets. Only the sealed restore path may proceed in this state.
		t.portGuard = func(m manifest) error { _, err := r.observe(t.root, m); return err }
		if e = t.portReady(s); e != nil {
			return "", e
		}
	} else {
		from, err := strictPlan(base)
		if err != nil {
			return "", err
		}
		to, err := strictPlan(input)
		if err != nil {
			return "", err
		}
		r, e = t.planChange(s, from, to)
		if e != nil {
			return "", e
		}
	}
	before, e := r.observe(t.root, s.current)
	if e != nil {
		return "", e
	}
	target, e := r.target()
	if e != nil {
		return "", e
	}
	plan := r.To
	if restoring {
		target = r.Before
		plan = r.From
	}
	check := func() error {
		current := portPlan{}
		if s.running() {
			current = old
		}
		for i, row := range plan.checkAgainst(t.pc, current) {
			if row.State != portFree && row.State != "保持不变" {
				return fmt.Errorf("%s %s %s，请重新检查", portNames[i], row.Port, row.State)
			}
		}
		return nil
	}
	if e = check(); e != nil {
		return "", e
	}
	if !restoring || s.running() {
		if t.pc.reload(t.root, false) != nil {
			return "", errors.New("当前网关配置检查失败")
		}
	}
	verb := "将进入维护、确认任务排空并停止两个服务。"
	if s.stopped() {
		verb = "两项服务当前已停止。请确认已人工排空、处于维护窗口。"
	}
	if !t.confirm(action + "\n实例    " + t.root + "\n当前" + old.summary() + "\n目标" + plan.summary() + "\n\n" + verb + "仅更改端口关联配置，随后启动并核实版本，保持维护。请确认已获授权、有可用备份且独占操作。不会修改防火墙或恢复数据库。") {
		return "cancelled", nil
	}
	if !unchanged(s, inspect(t.pc, t.root)) || !t.editAllowed() || s.running() && !t.pc.portsOwned(s) {
		return "", portDrift
	}
	if e = check(); e != nil {
		return "", e
	}
	a, e := beginEvent(t.root, action, "", nil)
	if e != nil {
		return "", e
	}
	defer a.finish(&err)
	a.Reference = r.ID
	if e = a.step("备份与写入"); e != nil {
		return "", e
	}
	if !restoring {
		if e = r.backup(t.root); e != nil {
			return "", e
		}
	}
	expected := before
	t.portGuard = func(m manifest) error {
		now, err := r.observe(t.root, m)
		if err != nil || now != expected {
			return portDrift
		}
		return nil
	}
	if e = t.portGuard(s.current); e != nil {
		return "", e
	}
	if s.running() {
		if e = t.applyLocked(stop, ""); e != nil {
			return "", e
		}
	} else if e = t.maintenance(s.config, true, false); e != nil {
		return "", e
	}
	if e = plan.requireFree(t.pc); e != nil {
		return "", errors.New("目标端口被占用或受限，未写入新配置。保留维护，请核对原服务后再启动")
	}
	if !restoring {
		if e = r.activate(t.root); e != nil {
			return "", e
		}
	}
	l.clearEditor()
	t.log("两项服务已停止，正在同步端口和本机检查地址")
	if e = t.portWrite(r, before, target); e != nil {
		return "", e
	}
	expected = target
	current := inspect(t.pc, t.root)
	if !current.stopped() || !current.belongs() || !current.config.ready() || planOf(current.config) != plan || current.config.maintenance != "开启" || validatePortSet(t.root, current.current) != nil || t.pc.reload(t.root, false) != nil {
		return "", errors.New("关联配置核实失败，已保留维护，请核对或还原原端口")
	}
	if e = plan.requireFree(t.pc); e != nil {
		return "", errors.New("目标端口已被占用，保持维护，请先核对或还原原端口")
	}
	if e = a.step("启动后端"); e != nil {
		return "", e
	}
	if e = t.applyLocked(start, ""); e != nil {
		return "", fmt.Errorf("保持维护，请先核实两项服务再还原或重试。%w", e)
	}
	if e = a.step("核实验收"); e != nil {
		return "", e
	}
	after := inspect(t.pc, t.root)
	if !after.running() || !after.belongs() || after.health != "UP" || after.identity != "一致" || after.entry != "维护响应 503" || planOf(after.config) != plan || t.portGuard(after.current) != nil {
		return "", portDrift
	}
	if !t.pc.portsOwned(after) {
		return "", errListenerOwner
	}
	if restoring {
		if e = clearPortRecord(t.root); e != nil {
			return "", e
		}
	}
	return action + "完成。服务健康、版本一致，仍在维护。核对 " + plan.url() + " 后手动恢复访问。", nil
}
