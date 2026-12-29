package main

import (
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
)

const releasePrefix = "manager-upgrade-"

var stepNames = []string{"复核环境", "校验并解包", "进入维护", "排空与停服", "切换版本", "启动与健康检查", "核实入口"}

type UpgradeRecord struct {
	ID     string `json:"id"`
	Time   string `json:"time"`
	From   string `json:"from"`
	Target string `json:"target"`
	Manual bool   `json:"manual"`
	Step   int    `json:"step"`
	Result string `json:"result"`
}
type journal struct {
	UpgradeRecord
	dir      string
	initial  manifest
	original configPair
}

func (j *journal) write() error {
	data, _ := json.Marshal(j.UpgradeRecord)
	return storeRecord(j.dir, releasePrefix+j.ID+".json", string(data))
}
func (t task) phase(step int) error {
	if t.event != nil && t.event.Task != firstInstall && (t.upgrade != nil || step >= 3) {
		if e := t.event.step(stepNames[step-1]); e != nil {
			return e
		}
	}
	if t.upgrade == nil {
		return nil
	}
	t.upgrade.Step = step
	if e := t.upgrade.write(); e != nil {
		return errors.New("无法更新本机升级记录，请核实现有状态")
	}
	t.log(fmt.Sprintf("第 %d/%d 步 · %s", step, len(stepNames), stepNames[step-1]))
	return nil
}
func (l *Live) Upgrades(root string) ([]UpgradeRecord, error) {
	if !l.busy.TryLock() {
		return nil, errBusy
	}
	defer l.busy.Unlock()
	if !same(root, l.job.root) || !l.job.editAllowed() {
		return nil, errors.New("无法核实管理员权限或服务目录")
	}
	dir, e := protectedDir(root)
	if e != nil {
		return nil, e
	}
	return readUpgrades(dir)
}
func readUpgrades(dir string) ([]UpgradeRecord, error) {
	ids, e := recordIDs(dir, releasePrefix, ".json")
	if e != nil {
		return nil, e
	}
	rows := []UpgradeRecord{}
	for _, id := range ids[:min(len(ids), 30)] {
		raw, e := readRegular(filepath.Join(dir, releasePrefix+id+".json"), 2048)
		var r UpgradeRecord
		if e != nil || json.Unmarshal([]byte(raw), &r) != nil || r.ID != id || !semver.MatchString(r.From) || !newer(r.Target, r.From) || r.Step < 1 || r.Step > len(stepNames) || (r.Result != "running" && r.Result != "ok" && r.Result != "failed" && r.Result != "cancelled") || r.Result == "ok" && r.Step != len(stepNames) {
			r = UpgradeRecord{ID: id, Result: "invalid"}
		}
		r.Time = recordTime(id)
		rows = append(rows, r)
	}
	return rows, nil
}

// Require the operator checklist for every desktop upgrade. A non-empty
// external digest always takes precedence over the missing-digest option.
func (t task) reviewUpgrade(in values) (*journal, error) {
	old, e := installed(t.root)
	if e != nil || !old.valid() || in["version"] != old.Version || in["commit"] != old.Commit {
		return nil, errors.New("当前版本未核实或已变化，请重新检查")
	}
	if e = upgradeAllowed(t.chosen.Manifest, old); e != nil {
		return nil, e
	}
	for k := range in {
		switch k {
		case "version", "commit", "expected", "manual", "backup", "window", "migration":
		default:
			return nil, errors.New("存在未知升级参数")
		}
	}
	if in["backup"] != "yes" || in["window"] != "yes" || in["migration"] != "yes" {
		return nil, errors.New("请核对备份、维护授权与数据库迁移")
	}
	external := strings.TrimSpace(in["expected"])
	manual := external == ""
	if !manual {
		_, e := hex.DecodeString(external)
		if e != nil || len(external) != 64 || !strings.EqualFold(external, t.chosen.Hash) {
			return nil, errors.New("独立 SHA-256 不匹配，请重新获取可信包")
		}
	} else if in["manual"] != "yes" {
		return nil, errors.New("缺少可信摘要，需明确选择人工核验")
	}
	pair, e := readPair(t.root)
	if e != nil {
		return nil, e
	}
	dir, e := protectedDir(t.root)
	if e != nil {
		return nil, e
	}
	if manual && !t.confirm("缺少独立可信的 SHA-256\n\n包内校验不能证明发布来源。请通过院内获批的交付记录独立验证来源、版本及交接人。无法确认请取消。\n\n已人工核实本次 v"+t.chosen.Manifest.Version+" 交付并授权例外？") {
		return nil, errReviewCancelled
	}
	return &journal{UpgradeRecord: UpgradeRecord{ID: newID(), From: old.Version, Target: t.chosen.Manifest.Version, Manual: manual, Step: 1, Result: "running"}, dir: dir, initial: old, original: pair}, nil
}

var errReviewCancelled = errors.New("取消核对")
var errDrainCancelled = errors.New("操作已取消，保留维护状态")

func (t task) verifyContext(m manifest) error {
	if t.portGuard != nil {
		return t.portGuard(m)
	}
	if t.upgrade == nil {
		return nil
	}
	j := t.upgrade
	p, e := readPair(t.root)
	if e != nil || p != j.original || pendingState(t.root) != "" || reviewBlocked(t.root) || !m.valid() || m.Version != j.initial.Version || m.Commit != j.initial.Commit || m.Config.Schema != j.initial.Config.Schema || m.Database.Min != j.initial.Database.Min || m.Database.Max != j.initial.Database.Max {
		return errors.New("确认后配置或版本清单已变化，请重新核实")
	}
	return nil
}
func (t task) runUpgrade() error {
	j := t.upgrade
	file := filepath.Join(j.dir, releasePrefix+j.ID+".json")
	if _, e := os.Lstat(file); !os.IsNotExist(e) || t.phase(1) != nil {
		return errors.New("无法创建升级记录，未进入维护")
	}
	result := t.applyLocked(deploy, "")
	j.Result = "ok"
	if result != nil {
		j.Result = "failed"
	}
	if errors.Is(result, errDrainCancelled) {
		j.Result = "cancelled"
	}
	if e := j.write(); e != nil {
		return errors.Join(result, errors.New("最终升级记录未保存，请核对实际服务和入口状态"))
	}
	return result
}
