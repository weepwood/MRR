package main

import (
	"context"
	"crypto/hmac"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

const localRole = "mrr_local_replica"
const localPass = "local-replica.pgpass"
const managedDB = "@newPG16"
const newPort = "@pgPort"
const dataVolume = "@pgDrive"
const localDB = "127.0.0.1"

var pgRefused = errors.New("仅支持已核实的本机 PostgreSQL 16 专用主库。请先核对现有 MRR 的连接和服务，不要重新安装")
var pgConflict = errors.New("已有同名账号或授权文件，已保留原配置。请核实凭据归属，不会重置口令")
var pgLogin = errors.New("无法核实本机数据库登录，请检查账号、密码、本机 SCRAM 认证和 PostgreSQL 服务")
var pgNeed = errors.New("主库需开启复制、允许本机复制连接并有至少 3 个发送进程。不会自动改数据库参数或重启")

// Only a verified saved instance may feed this path. No address or SQL from the view.
func localTarget(root string) (pgTarget, error) {
	p, e := readPair(root)
	if e != nil || pendingState(root) != "" {
		return pgTarget{}, pgRefused
	}
	c := parseProps(p.prod).values
	sec := parseProps(p.secret).values
	parts := jdbcPattern.FindStringSubmatch(c[jdbcKey])
	if parts == nil || sec[jdbcKey] != "" || parts[1] != localDB && parts[1] != "localhost" || !safeName(parts[3]) || !validPort(or(parts[2], "5432")) {
		return pgTarget{}, pgRefused
	}
	return pgTarget{localDB, or(parts[2], "5432"), parts[3], localRole, filepath.Join(root, "secrets", localPass)}, nil
}
func safeName(n string) bool {
	return vaultName.MatchString(n) && !strings.EqualFold(n, "postgres") && !strings.EqualFold(n, "replication") && !strings.HasPrefix(strings.ToLower(n), "template")
}
func freshInputs(v values) error {
	if v[managedDB] != "yes" {
		return pgRefused
	}
	drive, port := v[dataVolume], v[newPort]
	if len(drive) != 1 || drive[0] < 'C' || drive[0] > 'Z' || !validPort(port) {
		return errors.New("请填写有效的本机数据盘符和数据库端口")
	}
	for _, k := range portKeys {
		if port == v[k] {
			return errors.New("数据库端口不能与业务端口相同")
		}
	}
	v[jdbcKey] = "jdbc:postgresql://127.0.0.1:" + port + "/imgapi?currentSchema=app"
	v[dbUser] = "mrr_app"
	v[dbPass] = "M" + randomText(36)
	return nil
}

// Pre-encode only manager-generated random ASCII passwords using PostgreSQL's
// SCRAM-SHA-256 storage format. Raw passwords do not enter statements or argv.
func passwordRecord(password string) string {
	salt := make([]byte, 16)
	rand.Read(salt)
	key, err := pbkdf2.Key(sha256.New, password, salt, 4096, 32)
	if err != nil {
		panic(err)
	}
	mac := func(p string) []byte { h := hmac.New(sha256.New, key); h.Write([]byte(p)); return h.Sum(nil) }
	stored := sha256.Sum256(mac("Client Key"))
	enc := base64.StdEncoding.EncodeToString
	return "SCRAM-SHA-256$4096:" + enc(salt) + "$" + enc(stored[:]) + ":" + enc(mac("Server Key"))
}
func passLine(host string, d pgTarget, user, pass string) string {
	return host + ":" + d.port + ":" + d.db + ":" + user + ":" + strings.NewReplacer("\\", "\\\\", ":", "\\:").Replace(pass) + "\n"
}
func (p pgTools) safeSQL(db pgTarget, sql string) (string, error) {
	if db.host != localDB || !validPort(db.port) || !vaultName.MatchString(db.user) || !vaultName.MatchString(db.db) || !privatePath(db.passfile, false) {
		return "", pgRefused
	}
	ctx, cancel := context.WithTimeout(context.Background(), 30*time.Second)
	defer cancel()
	path, e := p.tool("psql")
	if e != nil {
		return "", e
	}
	cmd := p.command(ctx, path, db, "-XwqAt", "-v", "ON_ERROR_STOP=1", "-f", "-")
	cmd.Env = append(cmd.Env, "PGHOSTADDR="+localDB, "PGREQUIREAUTH=scram-sha-256", "PGGSSENCMODE=disable", "PGOPTIONS=-csearch_path=pg_catalog -cstatement_timeout=12s -clock_timeout=3s")
	cmd.Stdin = strings.NewReader(sql + "\n")
	var output boundedOutput
	cmd.Stdout = &output
	if cmd.Run() != nil {
		return "", pgLogin
	}
	return strings.TrimSpace(output.buf.String()), nil
}

type LocalReport struct {
	Database    string `json:"database"`
	Port        string `json:"port"`
	Version     string `json:"version"`
	Bytes       uint64 `json:"bytes"`
	Sessions    int    `json:"sessions"`
	Max         int    `json:"max"`
	Drive       string `json:"drive"`
	Checked     bool   `json:"checked"`
	Ready       bool   `json:"ready"`
	Notice      string `json:"notice"`
	Token       string `json:"token"`
	system, oid string
}

const pgOverview = `BEGIN READ ONLY;
SELECT current_setting('server_version_num'),pg_database_size(current_database()),(select count(*) from pg_stat_activity where backend_type='client backend'),current_setting('max_connections'),oid,
current_setting('wal_level') IN ('replica','logical') AND current_setting('max_wal_senders')::int>=3 AND current_setting('synchronous_standby_names')='',
NOT EXISTS(SELECT FROM pg_database WHERE NOT datistemplate AND datname NOT IN ('postgres',current_database())) AND NOT EXISTS(SELECT FROM pg_tablespace WHERE spcname NOT IN ('pg_default','pg_global'))
FROM pg_database WHERE datname=current_database() AND NOT pg_is_in_recovery()
AND inet_server_addr()='127.0.0.1' AND current_setting('server_version_num')::int/10000=16
AND to_regclass('app.mr_patient') IS NOT NULL AND to_regclass('app.flyway_schema_history') IS NOT NULL;
COMMIT;`

func (p pgTools) overview(db pgTarget) (LocalReport, error) {
	r := LocalReport{Database: db.db, Port: db.port}
	text, e := p.safeSQL(db, pgOverview)
	if e != nil {
		return r, e
	}
	a := strings.Split(text, "|")
	if len(a) != 7 {
		return r, pgRefused
	}
	vn, _ := strconv.Atoi(a[0])
	r.Version = "16." + strconv.Itoa(vn%10000)
	r.Bytes, _ = strconv.ParseUint(a[1], 10, 64)
	r.Sessions, _ = strconv.Atoi(a[2])
	r.Max, _ = strconv.Atoi(a[3])
	if _, e = strconv.ParseUint(a[4], 10, 32); e != nil || vn/10000 != 16 || r.Bytes == 0 {
		return r, pgRefused
	}
	r.oid = a[4]
	r.Checked = true
	if a[6] != "t" {
		r.Notice = "检测到其他业务库或自定义表空间，整库备份已暂停。保留原有备份方式。"
	} else if a[5] != "t" {
		r.Notice = pgNeed.Error()
	}
	return r, nil
}

type localBinding struct{ System, Database, Port, OID, Actor, Time, Volume string }

const bindingFile = "local-pg16.json"

func localBindingFor(d pgTarget) (localBinding, error) {
	var b localBinding
	if loadVault(filepath.Dir(d.passfile), bindingFile, &b) != nil || b.Database != d.db || b.Port != d.port || b.System == "" || !privatePath(d.passfile, false) || !exactPass(d) {
		return b, pgRefused
	}
	return b, nil
}
func (p pgTools) managerProbe(d pgTarget) (LocalReport, error) {
	b, e := localBindingFor(d)
	if e != nil {
		return LocalReport{}, e
	}
	r, e := p.overview(d)
	if e != nil {
		return r, e
	}
	id, e := p.safeSQL(d, "BEGIN READ ONLY; SELECT (pg_control_system()).system_identifier; COMMIT;")
	if e != nil || id != b.System || b.OID != r.oid {
		return r, vaultChanged
	}
	if err := p.identifyStream(d, b.System); err != nil {
		r.Notice = err.Error()
	}
	r.Ready = r.Notice == ""
	r.Drive = b.Volume
	r.system = id
	return r, nil
}

const authCheck = `BEGIN READ ONLY;
SELECT (pg_control_system()).system_identifier, oid, left(current_setting('data_directory'),1),
 (SELECT count(*) FROM pg_roles WHERE rolname IN ('mrr_ops_read','mrr_ops_backup')),
 EXISTS (SELECT FROM pg_roles WHERE rolname='mrr_local_replica'),
 NOT EXISTS (SELECT FROM pg_hba_file_rules WHERE error IS NOT NULL OR (auth_method='trust' AND type LIKE 'host%')),
 current_setting('listen_addresses') IN ('localhost','127.0.0.1','127.0.0.1,::1') OR NOT EXISTS (
 SELECT FROM pg_hba_file_rules WHERE type LIKE 'host%' AND auth_method<>'reject' AND
 (address IS NULL OR address NOT IN ('127.0.0.1','::1') OR netmask NOT IN ('255.255.255.255','ffff:ffff:ffff:ffff:ffff:ffff:ffff:ffff'))
 AND ('all'=ANY(user_name) OR 'mrr_local_replica'=ANY(user_name) OR 'mrr_ops_backup'=ANY(user_name) OR 'mrr_ops_read'=ANY(user_name) OR EXISTS(SELECT FROM unnest(user_name) u WHERE u ~ '^[+/]' OR u='sameuser')))
FROM pg_database WHERE datname=current_database() AND current_setting('is_superuser')='on';COMMIT;`

func (p pgTools) authorize(db, admin pgTarget, origin, actor string, prior LocalReport) error {
	if db.host != localDB || admin.host != db.host || admin.port != db.port || db.db != admin.db || !safeName(db.db) || db.user != localRole || !prior.Checked || prior.Notice != "" || prior.Database != db.db || prior.Port != db.port || actor == "" || origin != "localhost" && origin != localDB {
		return pgRefused
	}
	r, e := p.overview(admin)
	if e != nil {
		return e
	}
	if r.oid != prior.oid || r.Notice != "" {
		return pgRefused
	}
	data, e := p.safeSQL(admin, authCheck)
	if e != nil {
		return errors.New("本机管理员验证未通过，请核对 PostgreSQL 管理员权限及密码")
	}
	a := strings.Split(data, "|")
	if len(a) != 7 || a[1] != prior.oid {
		return pgRefused
	}
	if n, err := strconv.ParseUint(a[0], 10, 64); err != nil || n == 0 {
		return pgRefused
	}
	if a[5] != "t" || a[6] != "t" {
		return errors.New("数据库存在免密或宽泛远程规则，未创建账号。请先核实访问范围")
	}
	dir := filepath.Dir(db.passfile)
	file := filepath.Join(dir, "manager.pgpass")
	if !vaultDir(dir) || a[4] != "f" || !absentLocal(db.passfile) || !absentLocal(filepath.Join(dir, bindingFile)) {
		return pgConflict
	}
	addOps := a[3] == "0" && absentLocal(file)
	if !addOps {
		if a[3] != "2" || !privatePath(file, false) {
			return pgConflict
		}
		for _, user := range []string{"mrr_ops_read", "mrr_ops_backup"} {
			if !exactPass(pgTarget{origin, db.port, db.db, user, file}) {
				return pgConflict
			}
		}
	}
	password := randomText(36)
	repl := passLine(localDB, db, localRole, password)
	stream := db
	stream.db = "replication"
	repl += passLine(localDB, stream, localRole, password)
	// Start with no database privileges. A collision aborts the transaction.
	sql := fmt.Sprintf(`BEGIN;
 DO $guard$ BEGIN
 IF (pg_control_system()).system_identifier::text <> '%s' OR NOT EXISTS(SELECT FROM pg_database WHERE datname=current_database() AND oid=%s)
 OR pg_is_in_recovery() OR EXISTS(SELECT FROM pg_database WHERE NOT datistemplate AND datname NOT IN ('postgres',current_database()))
 THEN RAISE EXCEPTION 'target changed'; END IF; END $guard$;
 CREATE ROLE mrr_local_replica LOGIN REPLICATION PASSWORD '%s';
 GRANT pg_read_all_stats TO mrr_local_replica;
 GRANT EXECUTE ON FUNCTION pg_catalog.pg_control_system() TO mrr_local_replica;
 GRANT USAGE ON SCHEMA app TO mrr_local_replica;
 GRANT CONNECT ON DATABASE "%s" TO mrr_local_replica;
 `, a[0], a[1], passwordRecord(password), db.db)
	var creds string
	if addOps {
		for _, user := range []string{"mrr_ops_read", "mrr_ops_backup"} {
			pass := randomText(36)
			creds += passLine(origin, db, user, pass)
			sql += fmt.Sprintf("CREATE ROLE %s LOGIN PASSWORD '%s'; GRANT CONNECT ON DATABASE \"%s\" TO %s; GRANT USAGE ON SCHEMA app TO %s;\n", user, passwordRecord(pass), db.db, user, user)
		}
		sql += "GRANT pg_read_all_data TO mrr_ops_backup;\n"
		for _, w := range workSources {
			columns := "status,created_at"
			switch w.table {
			case "mr_scan":
				columns = "migration_status"
			case "mrr_data_quality_run":
				columns = "task_managed,status,started_at"
			case "migration_execution_fence":
				columns = "acquired_at"
			}
			sql += "GRANT SELECT (" + columns + ") ON app." + w.table + " TO mrr_ops_read;\n"
		}
	}
	if writeNew(db.passfile, repl) != nil {
		return vaultAccess
	}
	if addOps && writeNew(file, creds) != nil {
		return vaultAccess
	}
	binding := localBinding{a[0], db.db, db.port, a[1], actor, time.Now().Format(time.DateTime), strings.ToUpper(a[2])}
	if saveVault(dir, bindingFile, binding) != nil {
		return vaultAccess
	}
	if _, e = p.safeSQL(admin, sql+"COMMIT;"); e != nil {
		return errors.New("授权事务未确认。原业务和原凭据未被替换，请核实专用角色与受限文件，勿反复授权")
	}
	_, e = p.managerProbe(db)
	return e
}
func absentLocal(f string) bool { _, e := os.Lstat(f); return os.IsNotExist(e) }

type localProof struct {
	Report LocalReport
	Root   string
	Pair   [2][32]byte
	PID    uint32
	At     time.Time
}

func localSpec(s VaultSpec) bool {
	if s.Host != localDB || !safeName(s.Database) {
		return false
	}
	return s.policy()
}

func (p pgTools) createAppDB(admin pgTarget, pass string) error {
	if admin.db != "postgres" || len(pass) < 32 {
		return pgRefused
	}
	_, e := p.safeSQL(admin, fmt.Sprintf(`CREATE ROLE mrr_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION PASSWORD '%s';
 CREATE DATABASE imgapi WITH OWNER mrr_app TEMPLATE template0 ENCODING 'UTF8';
 REVOKE CONNECT ON DATABASE imgapi FROM PUBLIC;
 GRANT CONNECT ON DATABASE imgapi TO mrr_app;`, passwordRecord(pass)))
	return e
}

// Check a physical authentication rule with a read-only replication command.
// A successful SQL login alone doesn't prove pg_receivewal can connect.
func (p pgTools) identifyStream(db pgTarget, system string) error {
	if db.host != localDB || db.user != localRole {
		return pgRefused
	}
	db.db = "replication"
	if !privatePath(db.passfile, false) || !exactPass(db) {
		return pgRefused
	}
	ctx, cancel := context.WithTimeout(context.Background(), 12*time.Second)
	defer cancel()
	path, e := p.tool("psql")
	if e != nil {
		return e
	}
	cmd := p.command(ctx, path, db, "-XwqAt", "-d", "replication=true dbname=replication", "-c", "IDENTIFY_SYSTEM")
	cmd.Env = append(cmd.Env, "PGHOSTADDR="+localDB, "PGREQUIREAUTH=scram-sha-256", "PGGSSENCMODE=disable")
	var out boundedOutput
	cmd.Stdout = &out
	if cmd.Run() != nil || !strings.HasPrefix(out.buf.String(), system+"|") {
		return errors.New("本机复制登录未通过，请检查 PostgreSQL 对 127.0.0.1 的 replication 认证。保留原账号与备份")
	}
	return nil
}

// Only called by the new service bootstrap. Existing clusters never use this path.
func (p pgTools) prepareExtensions(admin pgTarget) error {
	if admin.db != "imgapi" || admin.host != localDB {
		return pgRefused
	}
	_, e := p.safeSQL(admin, "BEGIN; CREATE EXTENSION pg_stat_statements WITH SCHEMA public; CREATE EXTENSION pg_trgm WITH SCHEMA public; COMMIT;")
	return e
}
