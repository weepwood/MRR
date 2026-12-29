package main

import (
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"regexp"
	"sort"
	"strings"
	"time"
	"unicode/utf8"
)

const backupPrefix = "config-backup-"
const pendingName = "manager-pending.txt"

var recordID = regexp.MustCompile(`^[0-9]{8}T[0-9]{6}Z-[a-zA-Z0-9_-]{8}$`)

func newID() string { return time.Now().UTC().Format("20060102T150405Z") + "-" + randomText(6) }
func recordTime(id string) string {
	if !recordID.MatchString(id) {
		return ""
	}
	v, e := time.Parse("20060102T150405Z", id[:16])
	if e != nil {
		return ""
	}
	return v.Local().Format("2006-01-02 15:04:05")
}
func fingerprint(p configPair) string {
	h := p.digest()
	return fmt.Sprintf("%x", sha256.Sum256(append(h[0][:], h[1][:]...)))
}

func readRegular(path string, limit int64) (string, error) {
	fi, e := os.Lstat(path)
	if e != nil {
		return "", e
	}
	if !fi.Mode().IsRegular() || fi.Size() > limit {
		return "", errors.New("记录不是普通文件或超过大小限制")
	}
	b, e := os.ReadFile(path)
	if e != nil || int64(len(b)) != fi.Size() || !utf8.Valid(b) || strings.IndexByte(string(b), 0) >= 0 {
		return "", errors.New("记录无法核实")
	}
	return string(b), nil
}
func protectedDir(root string) (string, error) {
	d := filepath.Join(root, "secrets")
	if !normalTree(d) {
		return "", errors.New("受限目录无法核实")
	}
	return d, nil
}
func storeRecord(dir, name, text string) error {
	if !normalTree(dir) {
		return errors.New("记录目录不可用")
	}
	p := filepath.Join(dir, name)
	if fi, e := os.Lstat(p); e == nil && !fi.Mode().IsRegular() || e != nil && !os.IsNotExist(e) {
		return errors.New("记录路径异常")
	}
	tmp := filepath.Join(dir, ".record-"+randomText(12)+".tmp")
	if e := writeNew(tmp, text); e != nil {
		return e
	}
	defer os.Remove(tmp)
	if os.Rename(tmp, p) != nil || !exactFile(p, text) {
		return errors.New("无法更新受限记录")
	}
	return nil
}

// The marker is written ahead of the first replacement. A crash can leave a
// conservative warning, never a false indication that a restart was verified.
func pendingState(root string) string {
	dir, e := protectedDir(root)
	if e != nil {
		return "无法核对待重启记录"
	}
	marker, e := readRegular(filepath.Join(dir, pendingName), 128)
	if os.IsNotExist(e) {
		return ""
	}
	if e != nil {
		return "待重启记录无法核实，请核对配置"
	}
	pair, e := readPair(root)
	if e != nil || marker != fingerprint(pair) {
		return "待重启记录与当前配置不符，请先核对文件和备份"
	}
	return "配置待重启"
}
func acknowledgeRestart(root string, before configPair) error {
	dir, e := protectedDir(root)
	if e != nil {
		return e
	}
	path := filepath.Join(dir, pendingName)
	_, e = readRegular(path, 128)
	if os.IsNotExist(e) {
		return observeRestart(root, before, false)
	}
	now, err := readPair(root)
	if e != nil || err != nil || now != before || observeRestart(root, before, true) != nil || os.Remove(path) != nil {
		return errors.New("服务已通过检查，待重启记录未清除，请复核配置是否变化")
	}
	return nil
}

type Backup struct {
	ID    string `json:"id"`
	Time  string `json:"time"`
	State string `json:"state"`
	Valid bool   `json:"valid"`
}
type backupStamp struct{ ID, Checksum string }

func sealBackup(dir, id string, p configPair) error {
	data, _ := json.Marshal(backupStamp{id, fingerprint(p)})
	return writeNew(filepath.Join(dir, "manager.json"), string(data))
}
func verifyBackup(root, id string) (configPair, Backup) {
	b := Backup{ID: id, Time: recordTime(id), State: "文件异常"}
	var p configPair
	d, e := protectedDir(root)
	dir := filepath.Join(d, backupPrefix+id)
	if e != nil || b.Time == "" || !plainDir(dir) {
		return p, b
	}
	raw, e := readRegular(filepath.Join(dir, "manager.json"), 1024)
	if os.IsNotExist(e) {
		b.State = "无校验记录"
		return p, b
	}
	var stamp backupStamp
	if e != nil || json.Unmarshal([]byte(raw), &stamp) != nil || stamp.ID != id {
		return p, b
	}
	for key, dest := range map[string]*string{prodFile: &p.prod, secretFile: &p.secret} {
		text, err := readRegular(filepath.Join(dir, filepath.Base(key)), 1<<20)
		if err != nil || parseProps(text).status != "" {
			return configPair{}, b
		}
		*dest = text
	}
	if stamp.Checksum != fingerprint(p) {
		b.State = "校验失败"
		return configPair{}, b
	}
	b.Valid = true
	b.State = "完整"
	return p, b
}

func recordIDs(dir, prefix, suffix string) ([]string, error) {
	entries, e := os.ReadDir(dir)
	if e != nil {
		return nil, errors.New("无法读取本机记录")
	}
	ids := []string{}
	for _, entry := range entries {
		name := entry.Name()
		id := strings.TrimSuffix(strings.TrimPrefix(name, prefix), suffix)
		if name == prefix+id+suffix && recordTime(id) != "" {
			ids = append(ids, id)
		}
	}
	sort.Sort(sort.Reverse(sort.StringSlice(ids)))
	return ids, nil
}
func (l *Live) Backups(root string) ([]Backup, error) {
	if !l.busy.TryLock() {
		return nil, errBusy
	}
	defer l.busy.Unlock()
	if !same(root, l.job.root) || !l.job.editAllowed() {
		return nil, errors.New("需管理员权限和已核实的服务目录")
	}
	dir, e := protectedDir(root)
	if e != nil {
		return nil, e
	}
	ids, e := recordIDs(dir, backupPrefix, "")
	if e != nil {
		return nil, e
	}
	out := []Backup{}
	for _, id := range ids[:min(len(ids), 50)] {
		_, b := verifyBackup(root, id)
		out = append(out, b)
	}
	return out, nil
}

func (l *Live) BackupNow(root string) (msg string, err error) {
	if !l.busy.TryLock() {
		return "", errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	if !same(root, t.root) || !t.editAllowed() {
		return "", errors.New("实例或权限已变化")
	}
	if !t.confirm("备份配置\n目标    " + t.root + "\n\n备份包含凭据，仅保存在本机受限目录。确认创建？") {
		return "cancelled", nil
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return "", e
	}
	defer unlock()
	if !t.editAllowed() {
		return "", errors.New("请核对服务归属")
	}
	p, e := readPair(t.root)
	if e != nil {
		return "", e
	}
	a, e := beginEvent(root, "备份配置", "", nil)
	if e != nil {
		return "", e
	}
	defer a.finish(&err)
	if e = commitChanges(t.root, p, nil, os.Rename, a); e != nil {
		return "", e
	}
	return "已备份两份配置并核验完整性。", nil
}
