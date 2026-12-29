package main

import (
	"errors"
	"fmt"
	"strings"
	"time"
)

func (d *Desktop) SetDraft(dirty bool) { d.draft.Store(dirty) }

// The only target is the persisted, rechecked configuration, never a form.
// Require exact pgpass entries so a host edit cannot reuse a wildcard secret.
func exactPass(db pgTarget) bool {
	raw, e := readRegular(db.passfile, 65536)
	if e != nil {
		return false
	}
	want := db.host + ":" + db.port + ":" + db.db + ":" + db.user + ":"
	found := false
	for _, line := range strings.Split(raw, "\n") {
		v := strings.TrimSuffix(line, "\r")
		if v == "" || strings.HasPrefix(v, "#") {
			continue
		}
		parts := strings.SplitN(v, ":", 5)
		if len(parts) != 5 || parts[4] == "" {
			return false
		}
		for _, key := range parts[:4] {
			if strings.ContainsAny(key, "*\\") || key == "" {
				return false
			}
		}
		if strings.HasPrefix(v, want) {
			if found {
				return false
			}
			found = true
		}
	}
	return found
}
func (l *Live) ProbeConfiguredDB(root string) (msg string, err error) {
	if !l.busy.TryLock() {
		return "", errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	if !same(root, t.root) || !t.editAllowed() {
		return "", errors.New("需核实本机管理员和服务归属")
	}
	before, e := readPair(root)
	if e != nil {
		return "", e
	}
	db, e := t.databaseTarget(before, "mrr_ops_read")
	if e != nil {
		return "", e
	}
	if !exactPass(db) {
		return "", errors.New("请 DBA 为已保存的目标和只读角色设置专用口令记录，不能使用通配符")
	}
	if !t.confirm(fmt.Sprintf("复核配置文件中的数据库\n目标    %s:%s/%s\n\n请确认主机、库名和访问授权。仅使用 mrr_ops_read 读取主库、版本和关键表存在性。待重启时，运行服务可能仍使用不同目标。继续吗？", db.host, db.port, db.db)) {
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
	a, e := beginEvent(root, "复核数据库", "", []string{jdbcKey})
	if e != nil {
		return "", e
	}
	defer a.finish(&err)
	if e = a.step("读取主库"); e != nil {
		return "", e
	}
	if p, e := readPair(root); e != nil || p != before || !privatePath(db.passfile, false) || !exactPass(db) {
		return "", errors.New("确认后目标已变化，未发起连接")
	}
	data, e := t.pg.query(db, configuredProbeSQL)
	if e != nil {
		return "", e
	}
	if p, e := readPair(root); e != nil || p != before || !t.editAllowed() {
		return "", errors.New("现场发生变化，请重新复核")
	}
	if data != "ok" {
		return "", errors.New(or(map[string]string{"role": "请检查专用只读角色授权", "version": "数据库版本不是 PostgreSQL 16", "replica": "当前目标处于恢复状态，未核实为主库", "schema": "未找到病案主表或迁移记录表"}[data], "数据库返回结果无法核实"))
	}
	return time.Now().Format(time.DateTime) + " · 已保存目标为 PostgreSQL 16 主库，关键表存在。未验证业务账号或运行中的连接。", nil
}

const configuredProbeSQL = `SELECT CASE
 WHEN current_user <> 'mrr_ops_read' OR current_setting('transaction_read_only') <> 'on'
 OR (SELECT rolsuper OR rolbypassrls FROM pg_roles WHERE rolname=current_user) THEN 'role'
 WHEN current_setting('server_version_num')::int/10000 <> 16 THEN 'version'
 WHEN pg_is_in_recovery() THEN 'replica'
 WHEN to_regclass('app.mr_patient') IS NULL OR to_regclass('app.flyway_schema_history') IS NULL THEN 'schema'
 ELSE 'ok' END`
