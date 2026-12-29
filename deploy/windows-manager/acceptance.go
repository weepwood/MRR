package main

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
	"slices"
	"time"
)

const reviewFile = "manager-acceptance.json"

type ReviewView struct {
	ID    string   `json:"id"`
	Keys  []string `json:"keys"`
	State string   `json:"state"`
	Time  string   `json:"time"`
}
type evidence struct {
	ReviewView
	Digest string
}

func (v evidence) save(root string) error {
	dir, e := protectedDir(root)
	if e != nil {
		return e
	}
	b, _ := json.Marshal(v)
	if storeRecord(dir, reviewFile, string(b)) != nil {
		return errors.New("配置验收记录写入失败，请核对文件，勿继续升级")
	}
	return nil
}
func readEvidence(root string) (evidence, error) {
	d, e := protectedDir(root)
	if e != nil {
		return evidence{}, e
	}
	b, e := readRegular(filepath.Join(d, reviewFile), 8192)
	if os.IsNotExist(e) {
		return evidence{}, nil
	}
	var x evidence
	if e != nil || json.Unmarshal([]byte(b), &x) != nil || !validKeys(x.Keys) || len(x.Keys) == 0 || !validHash(x.Digest) || recordTime(x.ID) == "" || !validStamp(x.Time) || x.Time == "" || !slices.Contains([]string{"restart", "review", "accepted"}, x.State) {
		return evidence{}, errors.New("配置验收记录异常，请核对受限备份和文件")
	}
	return x, nil
}

// Previous saves leave an independent marker of their pre-restart snapshot.
// A lost checklist must not turn a managed installation into a legacy one.
func reviewMissing(root string) bool {
	_, err := os.Lstat(filepath.Join(root, "secrets", "manager-before-restart.txt"))
	return !os.IsNotExist(err)
}
func reviewStatus(root string) ReviewView {
	x, e := readEvidence(root)
	if e != nil {
		return ReviewView{State: "invalid"}
	}
	if x.ID == "" {
		if reviewMissing(root) {
			return ReviewView{State: "drift", Keys: editableKeys()}
		}
		return ReviewView{}
	}
	raw, e := readPair(root)
	if e != nil || fingerprint(raw) != x.Digest {
		return ReviewView{State: "drift", Keys: editableKeys()}
	}
	if pendingState(root) != "" {
		x.State = "restart"
	}
	return x.ReviewView
}
func reviewBlocked(root string) bool {
	state := reviewStatus(root).State
	return state != "" && state != "accepted"
}
func nextEvidence(root string, before, after configPair, id string, keys []string) (evidence, error) {
	prev, e := readEvidence(root)
	if e != nil {
		return evidence{}, e
	}
	if prev.ID != "" && prev.Digest != fingerprint(before) || prev.ID == "" && (pendingState(root) != "" || reviewMissing(root)) {
		keys = editableKeys()
	} else if prev.State != "accepted" {
		for _, key := range prev.Keys {
			if !slices.Contains(keys, key) {
				keys = append(keys, key)
			}
		}
	}
	return evidence{ReviewView{id, keys, "restart", time.Now().Format(time.DateTime)}, fingerprint(after)}, nil
}

// The process health check only unlocks human verification. It is not
// evidence that the program actually applied an individual setting.
func observeRestart(root string, before configPair, legacy bool) error {
	x, e := readEvidence(root)
	if e != nil {
		return e
	}
	if x.ID == "" && !legacy && !reviewMissing(root) {
		return nil
	}
	if x.ID == "" || x.Digest != fingerprint(before) {
		x = evidence{ReviewView{ID: newID(), Keys: editableKeys()}, fingerprint(before)}
	} else if x.State == "accepted" && !legacy {
		return nil
	}
	x.State = "review"
	x.Time = time.Now().Format(time.DateTime)
	x.ID = newID()
	return x.save(root)
}
func (t task) checkReview(id string, keys []string) (evidence, error) {
	bad := errors.New("请核对本次全部变更、当前配置与运行状态，刷新后再验收")
	if !t.editAllowed() || pendingState(t.root) != "" || !validKeys(keys) {
		return evidence{}, bad
	}
	x, e := readEvidence(t.root)
	if e != nil || x.State != "review" || x.ID != id || len(keys) != len(x.Keys) {
		return evidence{}, bad
	}
	for _, k := range x.Keys {
		if !slices.Contains(keys, k) {
			return evidence{}, bad
		}
	}
	s := inspect(t.pc, t.root)
	if t.ready(s, restart) != nil {
		return evidence{}, bad
	}
	p, e := readPair(t.root)
	if e != nil || fingerprint(p) != x.Digest {
		return evidence{}, bad
	}
	return x, nil
}
func (l *Live) AcceptConfig(root, id string, keys []string) (result string, err error) {
	if !l.busy.TryLock() {
		return "", errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	if !same(root, t.root) {
		return "", errors.New("实例已变化")
	}
	x, e := t.checkReview(id, keys)
	if e != nil {
		return "", e
	}
	initial := inspect(t.pc, t.root)
	if !t.confirm("人工验收配置\n实例    " + root + "\n配置    " + namesOf(x.Keys) + "\n\n请确认已逐项核实变更效果。健康与版本检查无法证明所有配置值已生效。验收后解除本次配置对升级的限制，继续吗？") {
		return "cancelled", nil
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return "", e
	}
	defer unlock()
	current, e := t.checkReview(id, keys)
	if e != nil || current.Digest != x.Digest || !unchanged(initial, inspect(t.pc, t.root)) {
		return "", errors.New("验收期间现场已变化，未解除升级限制")
	}
	a, e := beginEvent(root, "配置验收", "", x.Keys)
	if e != nil {
		return "", e
	}
	defer a.finish(&err)
	a.Reference = id
	if e = a.step("核实验收"); e != nil {
		return "", e
	}
	if _, e = t.checkReview(id, keys); e != nil {
		return "", e
	}
	x.State = "accepted"
	x.Time = time.Now().Format(time.DateTime)
	if e = x.save(root); e != nil {
		return "", e
	}
	return "已记录逐项人工验收，仍须执行升级前核对。", nil
}
