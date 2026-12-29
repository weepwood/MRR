package main

import (
	"errors"
	"strings"
)

type Change struct {
	Title   string `json:"title"`
	Before  string `json:"before"`
	After   string `json:"after"`
	Private bool   `json:"private"`
}
type RestoreView struct {
	Token string   `json:"token"`
	Rows  []Change `json:"rows"`
}
type selection struct {
	token, id       string
	include         bool
	current, backup [2][32]byte
}

func comparison(base values, delta edits) []Change {
	rows := []Change{}
	for _, f := range formFields {
		name := strings.Split(f.title, " · ")[0]
		if delta.secret[f.key] != "" {
			rows = append(rows, Change{name, "已隐藏", "将更新", true})
		} else if v := delta.prod[f.key]; v != "" {
			rows = append(rows, Change{name, or(base[f.key], "未设置或无法展示"), v, false})
		}
	}
	return rows
}
func changeSummary(rows []Change) string {
	labels := []string{}
	for _, row := range rows {
		labels = append(labels, row.Title)
	}
	return strings.Join(labels, "、")
}

// Read the values under the current instance, never from a client-provided
// path. Only the editor allowlist can be merged. Never restore signing keys.
func (t task) recovery(id string, include bool) (editSession, configPair, values, []Change, error) {
	s, e := t.openEditor()
	if e != nil {
		return s, configPair{}, nil, nil, e
	}
	current, e := readPair(t.root)
	if e != nil || current.digest() != s.hashes {
		return s, configPair{}, nil, nil, errors.New("当前配置发生变化")
	}
	backup, info := verifyBackup(t.root, id)
	if !info.Valid {
		return s, configPair{}, nil, nil, errors.New("备份无法核验，请重新选择")
	}
	public, private := parseProps(backup.prod).values, parseProps(backup.secret).values
	active, hidden := parseProps(current.prod).values, parseProps(current.secret).values
	in := values{}
	for _, f := range formFields {
		if f.key == javaKey {
			continue
		}
		_, a := public[f.key]
		_, b := private[f.key]
		if (f.masked() && a) || (!f.masked() && b) {
			return s, configPair{}, nil, nil, errors.New("备份配置来源冲突")
		}
		from, to := public, active
		if f.masked() {
			if !include {
				continue
			}
			from, to = private, hidden
		}
		if v := from[f.key]; v != "" && v != to[f.key] {
			in[f.key] = v
		}
	}
	const key, secret = "oss.access-key-id", "oss.access-key-secret"
	if in[key] != "" || in[secret] != "" {
		in[key], in[secret] = private[key], private[secret]
	}
	if len(in) == 0 {
		return s, backup, nil, []Change{}, nil
	}
	delta, e := validateEdits(in, active, false)
	if e != nil {
		return s, configPair{}, nil, nil, e
	}
	return s, backup, in, comparison(s.visible, delta), nil
}
func (l *Live) PreviewRestore(root, id string, include bool) (RestoreView, error) {
	if !l.busy.TryLock() {
		return RestoreView{}, errBusy
	}
	defer l.busy.Unlock()
	l.restore = selection{}
	if !same(root, l.job.root) {
		return RestoreView{}, errors.New("请重新载入目录")
	}
	s, b, changes, rows, e := l.job.recovery(id, include)
	defer clear(changes)
	if e != nil {
		return RestoreView{}, e
	}
	if len(rows) > 0 {
		l.restore = selection{randomText(24), id, include, s.hashes, b.digest()}
	}
	return RestoreView{l.restore.token, rows}, nil
}
func (l *Live) Restore(root, token string) (string, error) {
	if !l.busy.TryLock() {
		return "", errBusy
	}
	defer l.busy.Unlock()
	t, r := l.job, l.restore
	if !same(t.root, root) || token == "" || token != r.token || !t.editAllowed() {
		return "", errors.New("预览失效，请重新核对恢复范围")
	}
	s, b, in, rows, e := t.recovery(r.id, r.include)
	defer clear(in)
	if e != nil || s.hashes != r.current || b.digest() != r.backup {
		return "", errors.New("备份或当前文件已变化，请重新预览")
	}
	scope := "保留现有凭据和应用密钥。"
	if r.include {
		scope = "包含可编辑凭据，保留应用密钥。"
	}
	if !t.confirm("恢复配置\n目标    " + t.root + "\n备份    " + r.id + "\n\n" + changeSummary(rows) + "\n" + scope + "\n将先备份当前配置，不自动重启。请确认独占、授权及恢复范围。") {
		return "cancelled", nil
	}
	if r.include && !t.confirm("再次确认恢复备份中的可编辑凭据？\n\n旧凭据可能已经失效。请核对数据库、影像与存储服务的访问授权。") {
		return "cancelled", nil
	}
	l.clearEditor()
	unlock, e := t.pc.lock()
	if e != nil {
		return "", e
	}
	defer unlock()
	checked, info := verifyBackup(t.root, r.id)
	if !info.Valid || checked.digest() != r.backup {
		return "", errors.New("备份已变化，未恢复")
	}
	t.restoreSource = r.id
	t.category = "恢复配置"
	if e = t.saveLocked(s, in); e != nil {
		return "", e
	}
	return "已备份当前文件并恢复选定配置，请在维护窗口重启。", nil
}
