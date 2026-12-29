package main

import (
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

type RecoveryResult struct {
	ID       string `json:"id"`
	Drive    string `json:"drive"`
	Target   string `json:"target"`
	Last     string `json:"last"`
	Port     string `json:"port"`
	Stage    string `json:"stage"`
	Verified bool   `json:"verified"`
	Stopped  bool   `json:"stopped"`
	Accepted bool   `json:"accepted"`
}

func (p restorePlan) matches(token, actor string, cfg vaultConfig) bool {
	return token != "" && p.check.Token == token && actor != "" && actor == p.actor && cfg == p.cfg && time.Now().Before(p.expires) && p.end > p.base.Last && uint64(len(p.digests)) == p.end-p.base.Last && validDrive(p.check.Drive)
}

// Use the replica login only against an explicitly scoped, random loopback
// port. The source secret is neither modified nor passed on the command line.
func trialLogin(source pgTarget, port, dir string) (pgTarget, error) {
	var out pgTarget
	if source.host != localDB || source.user != localRole || !safeName(source.db) || !validPort(port) || source.port == port || !privatePath(source.passfile, false) || !exactPass(source) {
		return out, pgRefused
	}
	raw, e := readRegular(source.passfile, 65536)
	if e != nil {
		return out, pgRefused
	}
	prefix := source.host + ":" + source.port + ":" + source.db + ":" + source.user + ":"
	for _, line := range strings.Split(raw, "\n") {
		if strings.HasPrefix(line, prefix) {
			out = source
			out.port = port
			out.passfile = filepath.Join(dir, "trial.pgpass")
			if writeNew(out.passfile, localDB+":"+port+":"+source.db+":"+source.user+":"+strings.TrimSuffix(strings.TrimPrefix(line, prefix), "\r")+"\n") != nil {
				return pgTarget{}, vaultAccess
			}
			return out, nil
		}
	}
	return out, pgRefused
}

func isolatedSettings(p pgTools, dir string, b vaultBase, at time.Time, port string) error {
	// The original cluster's text configuration is untrusted. Only numeric
	// hot standby minima from pg_control are carried over.
	var out boundedOutput
	if p.run("pg_controldata", pgTarget{}, time.Minute, &out, dir) != nil {
		return vaultInvalid
	}
	settings := map[string]int{"max_connections": 4096, "max_prepared_transactions": 4096, "max_locks_per_transaction": 4096, "max_wal_senders": 4096, "max_worker_processes": 4096}
	var conf strings.Builder
	for _, s := range strings.Split(out.buf.String(), "\n") {
		k, v, found := strings.Cut(s, ":")
		if !found {
			continue
		}
		k = strings.TrimSuffix(strings.TrimSpace(k), " setting")
		if k == "max_prepared_xacts" {
			k = "max_prepared_transactions"
		}
		if k == "max_locks_per_xact" {
			k = "max_locks_per_transaction"
		}
		if max, ok := settings[k]; ok {
			n, e := strconv.Atoi(strings.TrimSpace(v))
			if e != nil || n < 0 || n > max {
				return vaultInvalid
			}
			fmt.Fprintf(&conf, "%s = %d\n", k, n)
			delete(settings, k)
		}
	}
	if len(settings) != 0 || !validPort(port) || b.Timeline < 1 || b.Timeline > 1<<32-1 {
		return vaultInvalid
	}
	// WAL is already staged in the private pg_wal directory. The constant
	// restore command only signals "not in archive"; it never copies from a server.
	fmt.Fprintf(&conf, `listen_addresses = '127.0.0.1'
port = %s
unix_socket_directories = ''
ssl = off
archive_mode = off
primary_conninfo = ''
shared_preload_libraries = ''
session_preload_libraries = ''
local_preload_libraries = ''
max_logical_replication_workers = 0
default_transaction_read_only = on
hot_standby = on
logging_collector = off
restore_command = 'exit 1'
recovery_target_timeline = '%d'
recovery_target_time = '%s'
recovery_target_inclusive = off
recovery_target_action = 'pause'
`, port, b.Timeline, at.UTC().Format("2006-01-02 15:04:05.999999-07:00"))
	for name, body := range map[string]string{"postgresql.conf": conf.String(), "postgresql.auto.conf": "", "pg_ident.conf": "", "pg_hba.conf": "host all " + localRole + " 127.0.0.1/32 scram-sha-256\n"} {
		if os.WriteFile(filepath.Join(dir, name), []byte(body), 0600) != nil {
			return vaultAccess
		}
	}
	// Inherit the trial ACL so the Windows restricted postgres process
	// can read the recovery marker.
	f, err := os.OpenFile(filepath.Join(dir, "recovery.signal"), os.O_CREATE|os.O_EXCL|os.O_WRONLY, 0600)
	if err != nil {
		return vaultAccess
	}
	return f.Close()
}

const trialSQL = `BEGIN READ ONLY;
SELECT (pg_control_system()).system_identifier, oid,
 pg_is_in_recovery(), pg_get_wal_replay_pause_state(),current_setting('transaction_read_only'),
 floor(extract(epoch from pg_last_xact_replay_timestamp())*1000000)::bigint,
 current_setting('recovery_target_inclusive'),current_setting('recovery_target_action')
FROM pg_database WHERE datname=current_database()
 AND current_setting('server_version_num')::int/10000=16 AND inet_server_addr()='127.0.0.1'
 AND current_user='mrr_local_replica'
 AND EXISTS (SELECT FROM pg_class WHERE oid=to_regclass('app.mr_patient') AND relkind IN ('r','p'))
 AND EXISTS (SELECT FROM pg_class WHERE oid=to_regclass('app.flyway_schema_history') AND relkind='r');
COMMIT;`

func pausedEvidence(raw string, b localBinding, target time.Time) (time.Time, bool) {
	a := strings.Split(raw, "|")
	if len(a) != 8 || a[0] != b.System || a[1] != b.OID || a[2] != "t" || a[3] != "paused" || a[4] != "on" || a[6] != "off" || a[7] != "pause" {
		return time.Time{}, false
	}
	us, e := strconv.ParseInt(a[5], 10, 64)
	at := time.UnixMicro(us)
	return at, e == nil && us > 0 && at.Before(target)
}

func trialPID(dir, port string) bool {
	raw, e := readRegular(filepath.Join(dir, "postmaster.pid"), 4096)
	lines := strings.Split(strings.ReplaceAll(raw, "\r", ""), "\n")
	if e != nil || len(lines) < 4 || !same(lines[1], dir) || lines[3] != port {
		return false
	}
	n, e := strconv.Atoi(lines[0])
	return e == nil && n > 0
}

// All paths originate from the manager; only the newly created tree is
// written. Never promote or resume replay, even after a successful query.
func (v vaultEngine) replay(p restorePlan, binding localBinding, work string, res *RecoveryResult, step func(string) error) (err error) {
	b := p.base
	if !v.safeBase(b) || p.cfg != v.cfg || binding.System != b.System || binding.Database != v.cfg.Spec.Database || binding.Port != v.cfg.Spec.Port || len(p.digests) == 0 || uint64(len(p.digests)) != p.end-b.Last {
		return errProof
	}
	if step("解压物理全量") != nil {
		return vaultAccess
	}
	if trialDirectory(work) != nil {
		return vaultAccess
	}
	data := filepath.Join(work, "data")
	wal := filepath.Join(data, "pg_wal")
	if os.Mkdir(data, 0700) != nil {
		return vaultAccess
	}
	base := v.basePath(b.ID)
	if e := unpackBase(filepath.Join(base, vaultParts[0]), data, b.Hashes[0], false, p.check.Need); e != nil {
		return e
	}
	if os.MkdirAll(wal, 0700) != nil {
		return vaultAccess
	}
	if e := unpackBase(filepath.Join(base, vaultParts[1]), wal, b.Hashes[1], true, p.check.Need); e != nil {
		return e
	}
	raw, e := readRegular(filepath.Join(base, vaultParts[2]), 128<<20)
	if e != nil || fmt.Sprintf("%x", sha256.Sum256([]byte(raw))) != b.Hashes[2] || os.WriteFile(filepath.Join(data, vaultParts[2]), []byte(raw), 0600) != nil {
		return vaultInvalid
	}
	if step("核实全量和配套日志") != nil {
		return vaultAccess
	}
	if v.tools.run("pg_verifybackup", pgTarget{}, 8*time.Hour, nil, data) != nil {
		return errors.New("pg_verifybackup 校验失败，保留隔离副本，请核实全量与工具版本")
	}
	files, e := v.walFiles()
	if e != nil {
		return e
	}
	for i, expected := range p.digests {
		n := b.Last + uint64(i) + 1
		hash, e := expandSegment(v, files[n], wal, n)
		if e != nil || expected != hash {
			return errProof
		}
	}
	listener, e := net.Listen("tcp4", "127.0.0.1:0")
	if e != nil {
		return errTrial
	}
	defer listener.Close()
	port := strconv.Itoa(listener.Addr().(*net.TCPAddr).Port)
	res.Port = port
	if e := isolatedSettings(v.tools, data, b, p.target, port); e != nil {
		return e
	}
	db, e := trialLogin(v.target(), port, filepath.Dir(work))
	if e != nil {
		return e
	}
	defer os.Remove(db.passfile)
	if step("在独立端口回放至目标之前") != nil {
		return vaultAccess
	}
	listener.Close()
	ctl := func(budget time.Duration, args ...string) error {
		return v.tools.run("pg_ctl", pgTarget{}, budget, nil, append([]string{"-D", data, "-w"}, args...)...)
	}
	res.Stopped = false
	defer func() {
		if trialPID(data, port) {
			if ctl(2*time.Minute, "-t", "100", "-m", "fast", "stop") == nil && absentLocal(filepath.Join(data, "postmaster.pid")) {
				res.Stopped = true
			}
		}
		if !res.Stopped {
			res.Verified = false
			err = errors.New("未能确认隔离实例关闭。已保留现场，禁止重复启动，请核实临时进程和日志")
		}
	}()
	if ctl(8*time.Hour, "-t", "28700", "-l", filepath.Join(work, "startup.log"), "start") != nil {
		if absentLocal(filepath.Join(data, "postmaster.pid")) {
			res.Stopped = true
		}
		return errTrial
	}
	if step("核实暂停、只读和业务表") != nil {
		return vaultAccess
	}
	deadline := time.Now().Add(8 * time.Hour)
	for trialPID(data, port) && time.Now().Before(deadline) {
		text, e := v.tools.safeSQL(db, trialSQL)
		if e != nil {
			return errTrial
		}
		if last, ok := pausedEvidence(text, binding, p.target); ok {
			res.Last = last.Local().Format(time.RFC3339Nano)
			if step("已核实回放暂停，准备停止临时库") != nil {
				return vaultAccess
			}
			res.Verified = true
			return nil
		}
		if !strings.Contains(text, "|t|not paused|on|") && !strings.Contains(text, "|t|pause requested|on|") {
			return errTrial
		}
		time.Sleep(1500 * time.Millisecond)
	}
	return errTrial
}

// A successful historical job is not sufficient to accept a copy. Re-read
// both receipts and the stopped PG16 cluster before and after the prompt.
func (v vaultEngine) checkTrialForAcceptance(parent string, expected RecoveryResult) error {
	if recordTime(expected.ID) == "" || !validDrive(expected.Drive) || !expected.Stopped || !expected.Verified || expected.Accepted || !vaultDir(parent) {
		return errProof
	}
	var latest, receipt RecoveryResult
	if loadVault(v.chain(), "latest-recovery.json", &latest) != nil || latest != expected ||
		loadVault(v.chain(), "recovery-"+expected.ID+".json", &receipt) != nil || receipt != expected {
		return errProof
	}
	return checkStoppedCopy(filepath.Join(parent, "trial-"+expected.ID, "data"), v.cfg.System)
}

var errCopyChanged = errors.New("无法确认隔离副本仍处于已核实的停止状态，请核对恢复目录、实例身份和进程。未登记验收")

func checkStoppedCopy(data, system string) error {
	control := filepath.Join(data, "global", "pg_control")
	if !normalTree(filepath.Dir(control)) || !absentLocal(filepath.Join(data, "postmaster.pid")) || !absentLocal(filepath.Join(data, "standby.signal")) {
		return errCopyChanged
	}
	version, err := readRegular(filepath.Join(data, "PG_VERSION"), 32)
	if err != nil || strings.TrimSpace(version) != "16" {
		return errCopyChanged
	}
	signal, err := os.Lstat(filepath.Join(data, "recovery.signal"))
	if err != nil || !signal.Mode().IsRegular() {
		return errCopyChanged
	}
	info, err := os.Lstat(control)
	if err != nil || !info.Mode().IsRegular() || info.Size() != 8192 {
		return errCopyChanged
	}
	f, err := os.Open(control)
	if err != nil {
		return errCopyChanged
	}
	defer f.Close()
	var identifier uint64
	if binary.Read(f, binary.LittleEndian, &identifier) != nil || identifier == 0 || strconv.FormatUint(identifier, 10) != system {
		return errCopyChanged
	}
	return nil
}
