package main

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

func parseSize(raw string) (uint64, error) {
	n, e := strconv.ParseUint(raw, 10, 62)
	if e != nil || n == 0 {
		return 0, errors.New("无法确认 PostgreSQL 16 主库和 MRR 数据库结构")
	}
	return n, nil
}

type Archive struct {
	Automatic     bool   `json:"automatic,omitempty"`
	Rolling       bool   `json:"rolling,omitempty"`
	Origin        string `json:"origin,omitempty"`
	ID            string `json:"id"`
	Time          string `json:"time"`
	OriginalSize  uint64 `json:"originalSize"`
	Size          int64  `json:"size"`
	Hash          string `json:"hash"`
	External      bool   `json:"external"`
	Independent   bool   `json:"independent"`
	IndependentAt string `json:"independentAt"`
	Attempted     string `json:"attempted"`
	Checked       string `json:"checked"`
	Drill         string `json:"drill"`
	DrillState    string `json:"drillState"`
	Problem       string `json:"problem"`
}

const archivePrefix = "db-"

func archiveDir(root string, create bool) (string, error) {
	dir, e := protectedDir(root)
	if e != nil {
		return "", e
	}
	d := filepath.Join(dir, "database-archives")
	if _, e = os.Lstat(d); os.IsNotExist(e) {
		if !create {
			return "", nil
		}
		if newPrivateDir(d) != nil {
			return "", errors.New("无法建立受限数据库备份目录")
		}
	}
	if !normalTree(d) || !privatePath(d, true) {
		return "", errors.New("备份目录权限不符合要求，仅允许管理员与 SYSTEM")
	}
	return d, nil
}
func (a Archive) file(d string) string { return filepath.Join(d, archivePrefix+a.ID+".dump") }
func (a Archive) store(d string) error {
	data, _ := json.Marshal(a)
	return storeRecord(d, archivePrefix+a.ID+".json", string(data))
}
func validStamp(v string) bool {
	if v == "" {
		return true
	}
	_, e := time.Parse(time.DateTime, v)
	return e == nil
}
func validHash(v string) bool { _, e := hex.DecodeString(v); return e == nil && len(v) == 64 }
func readArchive(d, id string) (Archive, error) {
	var a Archive
	err := errors.New("无法确认备份记录，拒绝继续")
	if d == "" || recordTime(id) == "" {
		return a, err
	}
	raw, e := readRegular(filepath.Join(d, archivePrefix+id+".json"), 4096)
	if e != nil || json.Unmarshal([]byte(raw), &a) != nil || a.ID != id || !validHash(a.Hash) || a.Size <= 0 || a.Checked == "" || !validStamp(a.IndependentAt) || !validStamp(a.Attempted) || !validStamp(a.Checked) || !validStamp(a.Drill) || a.DrillState != "" && a.DrillState != "failed" && a.DrillState != "running" || a.Drill != "" && a.DrillState != "" {
		return Archive{}, err
	}
	a.Time = recordTime(id)
	if a.Problem != "" {
		a.Problem = "上次复核未通过"
	}
	return a, nil
}
func archiveInfo(path string) (os.FileInfo, error) {
	fi, e := os.Lstat(path)
	if e != nil || !fi.Mode().IsRegular() || fi.Size() <= 0 || !normalTree(filepath.Dir(path)) || !privatePath(path, false) {
		return nil, errors.New("归档缺失、为空、含链接或权限不符合要求")
	}
	return fi, nil
}
func hashArchive(path string) (string, int64, error) {
	fi, e := archiveInfo(path)
	if e != nil {
		return "", 0, e
	}
	f, e := os.Open(path)
	if e != nil {
		return "", 0, errors.New("无法读取归档")
	}
	defer f.Close()
	h := sha256.New()
	n, e := io.Copy(h, f)
	after, err := f.Stat()
	if e != nil || err != nil || n != fi.Size() || !os.SameFile(fi, after) || after.ModTime() != fi.ModTime() {
		return "", 0, errors.New("读取时归档发生变化")
	}
	return hex.EncodeToString(h.Sum(nil)), n, nil
}
func (t task) verifyArchive(path string, a Archive, expected string) (Archive, error) {
	t.log("核对 PostgreSQL 自定义归档及 SHA-256")
	h, size, e := hashArchive(path)
	if e != nil {
		return a, e
	}
	if a.Hash != "" && (a.Hash != h || a.Size != size) {
		return a, errors.New("归档与登记时不符，禁止继续")
	}
	if expected != "" && (!validHash(expected) || !strings.EqualFold(h, expected)) {
		return a, errors.New("独立 SHA-256 不匹配，禁止继续")
	}
	if e = t.pg.run("pg_restore", pgTarget{}, 5*time.Minute, io.Discard, "--format=custom", "--list", path); e != nil {
		return a, errors.New("无法读取归档目录，请检查 PostgreSQL 16 工具和归档格式")
	}
	h2, n, e := hashArchive(path)
	if e != nil || h2 != h || n != size {
		return a, errors.New("归档在复核期间发生变化")
	}
	a.Checked = time.Now().Format(time.DateTime)
	a.Size = size
	a.Hash = h
	a.Problem = ""
	if expected != "" {
		a.Independent = true
		a.IndependentAt = a.Checked
	}
	return a, nil
}
func (t task) dumpArchive(dir string, db pgTarget) (Archive, error) {
	a := Archive{ID: newID()}
	// Require a primary and the MRR schema before reserving a file.
	size, e := t.pg.query(db, `SELECT pg_database_size(current_database()) WHERE current_setting('server_version_num')::int/10000=16 AND NOT pg_is_in_recovery() AND to_regclass('app.flyway_schema_history') IS NOT NULL AND to_regclass('app.mr_patient') IS NOT NULL`)
	if e != nil {
		return a, e
	}
	n, e := parseSize(size)
	if e != nil {
		return a, e
	}
	a.OriginalSize = n
	if t.pc.disk(dir) < n+(1<<30) {
		return a, errors.New("安装盘不满足数据库估算容量加 1 GiB 余量，请改用院方受控备份")
	}
	file := a.file(dir)
	part := file + ".partial"
	if _, e = os.Lstat(file); !os.IsNotExist(e) {
		return a, errors.New("目标归档已存在或状态不明")
	}
	out, e := newPrivateFile(part)
	if e != nil {
		return a, errors.New("无法独占创建受限备份")
	}
	t.log("正在生成 PostgreSQL 16 数据库逻辑备份")
	e = t.pg.run("pg_dump", db, 3*time.Hour, out, "--no-password", "--format=custom", "--lock-wait-timeout=15s")
	syncErr, closeErr := out.Sync(), out.Close()
	if e != nil || syncErr != nil || closeErr != nil {
		return a, errors.New("备份未完成，保留 .partial 文件供现场排查")
	}
	a, e = t.verifyArchive(part, a, "")
	if e != nil {
		return a, e
	}
	if _, e = os.Lstat(file); !os.IsNotExist(e) || os.Rename(part, file) != nil {
		return a, errors.New("未能发布新归档，保留文件供人工核实")
	}
	return a, nil
}
func (l *Live) Archives(root string) ([]Archive, error) {
	if !l.busy.TryLock() {
		return nil, errBusy
	}
	defer l.busy.Unlock()
	if !same(root, l.job.root) || !l.job.editAllowed() {
		return nil, errors.New("请核实管理员权限与当前实例")
	}
	d, e := archiveDir(root, false)
	rows := []Archive{}
	if d == "" || e != nil {
		return rows, e
	}
	ids, e := recordIDs(d, archivePrefix, ".json")
	if e != nil {
		return rows, e
	}
	for _, id := range ids[:min(len(ids), 50)] {
		a, err := readArchive(d, id)
		if err != nil {
			a = Archive{ID: id, Time: recordTime(id), Problem: "记录异常"}
		} else if !a.External {
			if fi, err := archiveInfo(a.file(d)); err != nil || fi.Size() != a.Size {
				a.Problem = "归档缺失或异常"
			}
		}
		rows = append(rows, a)
	}
	return rows, nil
}
func (l *Live) ArchiveAction(root, op, id, expected string) (msg string, err error) {
	if !l.busy.TryLock() {
		return "", errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	if !same(root, t.root) || !t.editAllowed() {
		return "", errors.New("请核实管理员权限与当前实例")
	}
	expected = strings.TrimSpace(expected)
	if expected != "" && !validHash(expected) {
		return "", errors.New("请输入 64 位 SHA-256")
	}
	title := map[string]string{"create": "手动备份数据库", "register": "登记院方备份", "verify": "重新校验归档", "drill": "隔离恢复演练"}[op]
	if title == "" {
		return "", errors.New("不支持的操作")
	}
	d, e := archiveDir(root, false)
	if e != nil {
		return "", e
	}
	a := Archive{}
	var db pgTarget
	message := title + "\n实例    " + root
	if op == "create" {
		db, e = t.target("mrr_ops_backup")
		if e != nil {
			return "", e
		}
		message += fmt.Sprintf("\n数据库    %s:%s/%s\n将整库逻辑备份保存至本机 secrets 下的 database-archives。含业务数据，请确认备份授权、可用空间和保管措施。", db.host, db.port, db.db)
	} else if op == "register" {
		a = Archive{ID: newID(), External: true}
	} else {
		a, e = readArchive(d, id)
		if e != nil {
			return "", e
		}
		message += "\n记录    " + a.ID
	}
	path := a.file(d)
	if a.External && op == "drill" {
		return "", errors.New("外部归档禁止演练")
	}
	if a.External {
		if l.pickArchive == nil {
			return "", errors.New("无法打开本机归档选择窗口")
		}
		path, e = l.pickArchive()
		if e != nil {
			return "", errors.New("归档选择失败")
		}
		if path == "" {
			return "cancelled", nil
		}
		if !l.local(path) || !strings.EqualFold(filepath.Ext(path), ".dump") || !normalTree(filepath.Dir(path)) {
			return "", errors.New("请选择本机受限目录中的 .dump 文件")
		}
		message += "\n只核实所选归档，不复制原文或保存路径。"
	}
	if op == "drill" {
		message += "\n仅在新建的独立临时实例演练。需足够的磁盘空间，严禁使用来源不明的归档。"
	}
	if !t.confirm(message + "\n\n确认继续？") {
		return "cancelled", nil
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return "", e
	}
	defer unlock()
	if !t.editAllowed() {
		return "", errors.New("权限或服务已变化")
	}
	event, e := beginEvent(root, title, "", nil)
	if e != nil {
		return "", e
	}
	defer event.finish(&err)
	event.Reference = a.ID
	if e = event.step(map[bool]string{true: "手动备份", false: "归档核验"}[op == "create"]); e != nil {
		return "", e
	}
	d, e = archiveDir(root, true)
	if e != nil {
		return "", e
	}
	if op == "create" {
		current, err := t.target("mrr_ops_backup")
		if err != nil || current != db {
			return "", errors.New("数据库目标发生变化")
		}
		a, e = t.dumpArchive(d, db)
		event.Reference = a.ID
	} else {
		if op != "register" {
			cur, err := readArchive(d, id)
			if err != nil || cur != a {
				return "", errors.New("登记记录已变化，请刷新")
			}
		}
		a, e = t.verifyArchive(path, a, expected)
		if e != nil && op != "register" {
			a.Problem = "上次复核未通过"
			if a.store(d) != nil {
				return "", errors.New("复核失败且无法记录结果，请立即核对归档")
			}
		}
	}
	if e != nil {
		return "", e
	}
	if op == "drill" {
		a.Drill = ""
		if e = event.step("临时还原"); e != nil {
			return "", e
		}
		a.DrillState = "running"
		a.Attempted = time.Now().Format(time.DateTime)
		if e = a.store(d); e != nil {
			return "", errors.New("演练前记录失败")
		}
		if e = t.drill(d, a); e != nil {
			a.DrillState = "failed"
			if a.store(d) != nil {
				return "", fmt.Errorf("%w，演练结果无法保存", e)
			}
			return "", e
		}
		a.DrillState = ""
		a.Drill = time.Now().Format(time.DateTime)
	}
	if e = a.store(d); e != nil {
		return "", errors.New("归档记录未写入，请核查受限目录")
	}
	return title + "完成", nil
}
