package main

import (
	"context"
	"crypto/sha256"
	"errors"
	"fmt"
	"net/netip"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strconv"
	"strings"
	"time"
)

const vaultMode = "--vault-pull"
const vaultRole = "mrr_ops_replica"
const reserve = 2 << 30

var (
	vaultAccess  = errors.New("请核对备份机、固定磁盘、受限目录及管理员权限")
	vaultFiles   = errors.New("请 DBA 在受限目录准备 root.crt 和 replica.pgpass，需精确匹配业务库与 replication 两条记录")
	vaultServer  = errors.New("无法核实 PG16 专用主库，请核对网络、TLS、复制权限、WAL 保留量和数据库设置")
	vaultChanged = errors.New("集群、时间线或证书已变化，请核对后重新授权")
	vaultInvalid = errors.New("备份组文件或校验异常，保留现场，请人工核查")
	vaultSpace   = errors.New("备份盘可用空间不足，请扩容后重试")
	vaultName    = regexp.MustCompile(`^[a-zA-Z_][a-zA-Z_0-9]{0,62}$`)
)

type VaultSpec struct {
	Host     string `json:"host"`
	Port     string `json:"port"`
	Database string `json:"database"`
	Drive    string `json:"drive"`
	Weekday  int    `json:"weekday"`
	Clock    string `json:"clock"`
	Keep     int    `json:"keep"`
}

func (s VaultSpec) valid() bool {
	ip, e := netip.ParseAddr(s.Host)
	return e == nil && ip.Is4() && ip.IsPrivate() && s.policy()
}
func (s VaultSpec) policy() bool {
	return validPort(s.Port) && vaultName.MatchString(s.Database) && s.Database != "replication" && !strings.EqualFold(s.Database, "postgres") && !strings.HasPrefix(strings.ToLower(s.Database), "template") &&
		len(s.Drive) == 1 && s.Drive[0] >= 'C' && s.Drive[0] <= 'Z' && s.Weekday >= 1 && s.Weekday <= 7 && planClock(s.Clock) && (s.Keep == 0 || s.Keep >= 2 && s.Keep <= 8)
}
func (s VaultSpec) rule() backupRule { return backupRule{Clock: s.Clock, Weekday: s.Weekday} }
func (s VaultSpec) due(now time.Time, day string) bool {
	at := appointment(now, s.Clock)
	return s.rule().matches(now) && now.Format(time.DateOnly) > day && !now.Before(at) && now.Sub(at) <= 2*time.Hour
}

type vaultConfig struct {
	Instance                       string
	ID, Actor, CA, System, Started string
	Timeline, Segment              uint64
	Spec                           VaultSpec
	Enabled                        bool
}
type vaultEngine struct {
	cfg   vaultConfig
	root  string
	tools pgTools
	free  func() uint64
}

func (v vaultEngine) chain() string             { return filepath.Join(v.root, "chain-"+v.cfg.ID) }
func (v vaultEngine) walDir() string            { return filepath.Join(v.chain(), "wal") }
func (v vaultEngine) basePath(id string) string { return filepath.Join(v.chain(), "base-"+id) }
func vaultDir(dir string) bool                  { return normalTree(dir) && privatePath(dir, true) }
func (v vaultEngine) initChain() error {
	if !vaultDir(v.root) || recordTime(v.cfg.ID) == "" || newPrivateDir(v.chain()) != nil || newPrivateDir(v.walDir()) != nil {
		return vaultAccess
	}
	return nil
}
func (v vaultEngine) target() pgTarget {
	s := v.cfg.Spec
	if v.cfg.Instance != "" {
		return pgTarget{localDB, s.Port, s.Database, localRole, filepath.Join(v.cfg.Instance, "secrets", localPass)}
	}
	return pgTarget{s.Host, s.Port, s.Database, vaultRole, filepath.Join(v.root, "replica.pgpass")}
}
func (v vaultEngine) local() error {
	if !vaultDir(v.root) {
		return vaultAccess
	}
	db := v.target()
	if !privatePath(db.passfile, false) || !exactPass(db) {
		return vaultFiles
	}
	db.db = "replication"
	if !exactPass(db) {
		return vaultFiles
	}
	if v.cfg.Instance != "" {
		b, e := localBindingFor(v.target())
		if e != nil || v.cfg.CA != "" || b.System != v.cfg.System || v.cfg.Spec.Host != localDB {
			return vaultChanged
		}
		return nil
	}
	ca := filepath.Join(v.root, "root.crt")
	raw, e := readRegular(ca, 1<<20)
	if e != nil || !privatePath(ca, false) || !strings.Contains(raw, "BEGIN CERTIFICATE") {
		return vaultFiles
	}
	if fmt.Sprintf("%x", sha256.Sum256([]byte(raw))) != v.cfg.CA {
		return vaultChanged
	}
	return nil
}
func (v *vaultEngine) prepare() error {
	if !vaultDir(v.root) {
		return vaultAccess
	}
	if v.cfg.Instance == "" {
		ca, e := readRegular(filepath.Join(v.root, "root.crt"), 1<<20)
		if e != nil {
			return vaultFiles
		}
		v.cfg.CA = fmt.Sprintf("%x", sha256.Sum256([]byte(ca)))
	}
	if e := v.local(); e != nil {
		return e
	}
	for _, name := range []string{"psql", "pg_receivewal", "pg_basebackup"} {
		p, e := v.tools.tool(name)
		if e != nil {
			return e
		}
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		out, err := v.tools.command(ctx, p, pgTarget{}, "--version").Output()
		cancel()
		if err != nil || !pg16Version.Match(out) {
			return errors.New("请准备 PostgreSQL 16 的 psql、pg_receivewal 和 pg_basebackup")
		}
	}
	return nil
}
func (v vaultEngine) command(ctx context.Context, name string, args ...string) (*exec.Cmd, error) {
	if e := v.local(); e != nil {
		return nil, e
	}
	path, e := v.tools.tool(name)
	if e != nil {
		return nil, e
	}
	db := v.target()
	if name != "psql" {
		db.db = "replication"
	}
	cmd := v.tools.command(ctx, path, db, args...)
	if v.cfg.Instance != "" {
		cmd.Env = append(cmd.Env, "PGHOSTADDR="+localDB, "PGREQUIREAUTH=scram-sha-256", "PGGSSENCMODE=disable", "PGAPPNAME=MRR-"+name+"-"+v.cfg.ID)
		return cmd, nil
	}
	cmd.Env = append(cmd.Env, "PGSSLMODE=verify-full", "PGSSLROOTCERT="+filepath.Join(v.root, "root.crt"), "PGGSSENCMODE=disable", "PGHOSTADDR="+db.host, "PGCHANNELBINDING=require", "PGAPPNAME=MRR-"+name+"-"+v.cfg.ID)
	return cmd, nil
}

type vaultProbe struct {
	Current, Bytes, Lag uint64
	Stream              bool
}

func (v *vaultEngine) inspect(ctx context.Context, first bool) (vaultProbe, error) {
	return v.probe(ctx, first, true)
}
func (v *vaultEngine) probe(ctx context.Context, first, capacity bool) (vaultProbe, error) {
	var p vaultProbe
	if recordTime(v.cfg.ID) == "" {
		return p, vaultAccess
	}
	ctx, cancel := context.WithTimeout(ctx, 15*time.Second)
	defer cancel()
	// Fixed read-only projection. Neither a draft identifier nor a query
	// supplied by the web view may be interpolated into SQL.
	// Avoid traversing a large database directory on each heartbeat.
	size := "1"
	if capacity {
		size = "pg_database_size(current_database())"
	}
	gate := "AND pg_size_bytes(current_setting('wal_keep_size'))>=67108864"
	if v.cfg.Instance != "" {
		b, e := localBindingFor(v.target())
		if e != nil {
			return p, vaultChanged
		}
		oid, err := strconv.ParseUint(b.OID, 10, 32)
		if err != nil || oid == 0 {
			return p, vaultChanged
		}
		// Local capture uses the existing keep policy. Recheck the database OID
		// as well as the cluster, without altering the server or allocating a slot.
		gate = fmt.Sprintf("AND inet_server_addr()='127.0.0.1' AND (SELECT oid FROM pg_database WHERE datname=current_database())=%d", oid)
	}
	sql := `BEGIN READ ONLY; SET LOCAL statement_timeout='8s'; SET LOCAL search_path=pg_catalog;
 SELECT (pg_control_system()).system_identifier,
 pg_walfile_name(pg_current_wal_lsn()),pg_size_bytes(current_setting('wal_segment_size')),
 ` + size + `,
 coalesce((select greatest(pg_wal_lsn_diff(pg_current_wal_lsn(),flush_lsn),0)::bigint
 from pg_stat_replication where usename=current_user and client_addr=inet_client_addr()
 and state='streaming' and flush_lsn is not null and application_name='MRR-pg_receivewal-` + v.cfg.ID + `' limit 1),-1)
 FROM pg_roles WHERE rolname=current_user AND rolreplication AND NOT rolsuper
 AND pg_has_role(current_user,'pg_read_all_stats','USAGE') AND NOT pg_is_in_recovery() AND current_setting('server_version_num')::int / 10000=16
 AND current_setting('wal_level') IN ('replica','logical')
 AND current_setting('synchronous_standby_names')=''
 AND current_setting('max_wal_senders')::int>=3
 ` + gate + `
 AND NOT EXISTS (SELECT 1 FROM pg_tablespace WHERE spcname NOT IN ('pg_default','pg_global'))
 AND NOT EXISTS (SELECT 1 FROM pg_database WHERE NOT datistemplate AND datname NOT IN ('postgres',current_database()))
 AND to_regclass('app.mr_patient') IS NOT NULL AND to_regclass('app.flyway_schema_history') IS NOT NULL;
 COMMIT`
	cmd, e := v.command(ctx, "psql", "-XwqAt", "-v", "ON_ERROR_STOP=1", "-c", sql)
	if e != nil {
		return p, e
	}
	var b boundedOutput
	cmd.Stdout = &b
	if cmd.Run() != nil {
		return p, vaultServer
	}
	a := strings.Split(strings.TrimSpace(b.buf.String()), "|")
	if len(a) != 5 {
		return p, vaultServer
	}
	system, e := strconv.ParseUint(a[0], 10, 64)
	if e != nil || system == 0 {
		return p, vaultServer
	}
	seg, e := strconv.ParseUint(a[2], 10, 64)
	if e != nil || !segmentOK(seg) {
		return p, vaultServer
	}
	timeline, index, ok := walNumber(a[1], seg)
	if !ok {
		return p, vaultServer
	}
	p.Current = index
	if p.Bytes, e = strconv.ParseUint(a[3], 10, 64); e != nil || p.Bytes == 0 {
		return p, vaultServer
	}
	if a[4] != "-1" {
		if p.Lag, e = strconv.ParseUint(a[4], 10, 64); e != nil {
			return p, vaultServer
		}
		p.Stream = true
	}
	if first && v.cfg.Instance != "" && v.cfg.System != a[0] {
		return p, vaultChanged
	}
	if first {
		v.cfg.System = a[0]
		v.cfg.Timeline = timeline
		v.cfg.Segment = seg
	}
	if v.cfg.System != a[0] || v.cfg.Timeline != timeline || v.cfg.Segment != seg {
		return p, vaultChanged
	}
	return p, nil
}

func (v vaultEngine) receive(ctx context.Context) (<-chan error, error) {
	if !vaultDir(v.walDir()) || !vaultDir(v.chain()) {
		return nil, vaultAccess
	}
	cmd, e := v.command(ctx, "pg_receivewal", "-w", "--no-loop", "--synchronous", "--status-interval=5", "--compress=gzip:3", "-D", v.walDir())
	if e != nil {
		return nil, e
	}
	if cmd.Start() != nil {
		return nil, vaultServer
	}
	done := make(chan error, 1)
	go func() { done <- cmd.Wait(); close(done) }()
	return done, nil
}

func (v vaultEngine) full(ctx context.Context, fast bool) (vaultBase, error) {
	var b vaultBase
	p, e := v.inspect(ctx, false)
	if e != nil {
		return b, e
	}
	if !p.Stream || !vaultDir(v.chain()) {
		return b, vaultServer
	}
	if v.free() < p.Bytes+reserve {
		return b, vaultSpace
	}
	id := newID()
	tmp := filepath.Join(v.chain(), "incomplete-"+id)
	if newPrivateDir(tmp) != nil {
		return b, vaultAccess
	}
	args := []string{"-w", "--format=tar", "--wal-method=stream", "--no-slot", "--compress=client-gzip:6", "--manifest-checksums=SHA256", "--no-clean", "-D", tmp}
	if fast {
		args = append(args, "--checkpoint=fast")
	}
	cmd, e := v.command(ctx, "pg_basebackup", args...)
	if e != nil {
		return b, e
	}
	if cmd.Run() != nil {
		return b, errors.New("全量备份未完成，请检查网络、容量和复制权限，未清理旧组")
	}
	completed := time.Now().UTC().Format(time.RFC3339Nano)
	b, e = v.checkTar(ctx, tmp, id)
	b.CompletedUTC = completed
	if e != nil {
		return b, e
	}
	if _, e = v.inspect(ctx, false); e != nil {
		return b, e
	}
	if ctx.Err() != nil || !vaultDir(tmp) || saveVault(tmp, "verified.json", b) != nil || os.Rename(tmp, v.basePath(id)) != nil {
		return b, vaultInvalid
	}
	return b, nil
}
