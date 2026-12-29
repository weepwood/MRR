package main

import (
	"crypto/sha256"
	"errors"
	"os"
	"path/filepath"
	"strings"
	"unicode/utf8"
)

// Refuse anything the conservative properties reader cannot round-trip.
func rewrite(text string, changes values) (string, error) {
	p := parseProps(text)
	if p.status != "" {
		return "", errors.New(p.status)
	}
	bom := strings.TrimPrefix(text, "\ufeff")
	prefix := text[:len(text)-len(bom)]
	lines := strings.SplitAfter(bom, "\n")
	found := map[string]bool{}
	for i, line := range lines {
		k, _, has := strings.Cut(line, "=")
		k = strings.TrimSpace(k)
		v, ok := changes[k]
		if !has || !ok {
			continue
		}
		suffix := line[len(strings.TrimRight(line, "\r\n")):]
		lines[i] = line[:strings.IndexByte(line, '=')+1] + v + suffix
		found[k] = true
	}
	result := prefix + strings.Join(lines, "")
	newline := "\n"
	if strings.Contains(text, "\r\n") {
		newline = "\r\n"
	}
	for k, v := range changes {
		if found[k] {
			continue
		}
		if !strings.HasSuffix(result, "\n") {
			result += newline
		}
		result += k + "=" + v + newline
	}
	q := parseProps(result)
	if len(result) > 1<<20 || q.status != "" {
		return "", errors.New("新配置无法安全回读")
	}
	for k, v := range changes {
		if q.values[k] != v {
			return "", errors.New("配置回读不一致")
		}
	}
	return result, nil
}

type configPair struct{ prod, secret string }
type editSession struct {
	root    string
	hashes  [2][32]byte
	visible values
}

func (p configPair) digest() [2][32]byte {
	return [2][32]byte{sha256.Sum256([]byte(p.prod)), sha256.Sum256([]byte(p.secret))}
}
func readPair(root string) (configPair, error) {
	var pair configPair
	if !normalTree(root) {
		return pair, errors.New("安装目录含链接或不可用")
	}
	for rel, dest := range map[string]*string{prodFile: &pair.prod, secretFile: &pair.secret} {
		path := filepath.Join(root, rel)
		fi, err := os.Lstat(path)
		if !plainDir(filepath.Dir(path)) || err != nil || !fi.Mode().IsRegular() || fi.Size() > 1<<20 {
			return pair, errors.New("配置缺失、含链接或文件过大")
		}
		data, err := os.ReadFile(path)
		if err != nil || !utf8.Valid(data) || strings.IndexByte(string(data), 0) >= 0 || parseProps(string(data)).status != "" {
			return pair, errors.New("配置需为无重复键的 UTF-8 单行键值文件")
		}
		*dest = string(data)
	}
	return pair, nil
}
func normalTree(path string) bool {
	if !filepath.IsAbs(path) {
		return false
	}
	for {
		if !plainDir(path) {
			return false
		}
		parent := filepath.Dir(path)
		if parent == path {
			return true
		}
		path = parent
	}
}
func (t task) editAllowed() bool {
	if !t.pc.admin() {
		return false
	}
	for _, id := range []string{backend, gateway} {
		s := t.pc.service(id)
		if !same(s.root, t.root) || (s.state != running && s.state != stopped) {
			return false
		}
	}
	return true
}
func (t task) openEditor() (editSession, error) {
	var s editSession
	if !t.editAllowed() {
		return s, errors.New("编辑需管理员权限和两项服务的可信注册目录")
	}
	raw, e := readPair(t.root)
	if e != nil {
		return s, e
	}
	s = editSession{t.root, raw.digest(), values{}}
	p, sec := parseProps(raw.prod), parseProps(raw.secret)
	for _, f := range formFields {
		if f.key == javaKey {
			continue
		}
		_, prod := p.values[f.key]
		_, private := sec.values[f.key]
		if (f.masked() && prod) || (!f.masked() && private) {
			return editSession{}, errors.New("配置来源冲突，请核对普通与受限配置")
		}
		if f.masked() || !prod {
			continue
		}
		val := p.values[f.key]
		if clean, err := f.check(val); err == nil && clean == val {
			s.visible[f.key] = val
		}
	}
	return s, nil
}
func (t task) save(s editSession, input values) error {
	if !same(s.root, t.root) || !t.editAllowed() {
		return errors.New("实例或权限已变化")
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return e
	}
	defer unlock()
	return t.saveLocked(s, input)
}
func (t task) saveLocked(s editSession, input values) (err error) {
	if activePortRecord(t.root) {
		return portPending
	}
	if !t.editAllowed() || !same(t.root, s.root) {
		return errors.New("实例或权限已变化")
	}
	label := saveConfig
	if t.restoreSource != "" {
		label = "恢复配置"
	}
	a, err := beginEvent(t.root, label, t.category, nil)
	if err != nil {
		return err
	}
	defer a.finish(&err)
	a.Reference = t.restoreSource
	if err = a.step("复核配置"); err != nil {
		return err
	}
	raw, e := readPair(t.root)
	if e != nil || raw.digest() != s.hashes {
		return errors.New("配置已更改或不可用，请重新打开编辑页")
	}
	delta, e := validateEdits(input, parseProps(raw.prod).values, false)
	if e != nil {
		return e
	}
	changed := map[string]string{}
	for path, part := range map[string]struct {
		before  string
		changes values
	}{prodFile: {raw.prod, delta.prod}, secretFile: {raw.secret, delta.secret}} {
		if len(part.changes) == 0 {
			continue
		}
		body, err := rewrite(part.before, part.changes)
		if err != nil {
			return err
		}
		changed[path] = body
	}
	if !t.editAllowed() {
		return errors.New("服务状态已变化")
	}
	a.Keys = keysOf(delta)
	if e = commitChanges(t.root, raw, changed, os.Rename, a); e != nil {
		return e
	}
	t.log("已备份并复核配置。需按维护流程重启后端使变更生效")
	return nil
}
