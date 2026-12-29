package main

import (
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"net"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Never accept a restore destination. A trial uses a disposable cluster,
// a random bootstrap identity, and a separate unprivileged database owner.
func (t task) drill(dir string, a Archive) (err error) {
	if a.External || a.OriginalSize == 0 || a.OriginalSize > 1<<62 || !validHash(a.Hash) || recordTime(a.ID) == "" {
		return errors.New("仅允许本管理器生成、已核实容量的本机归档")
	}
	if t.pc.disk(dir) < a.OriginalSize+(1<<30) {
		return errors.New("演练可用空间不足，请预留原数据库容量和至少 1 GiB 余量")
	}
	files, e := os.ReadDir(dir)
	if e != nil {
		return errors.New("无法核实演练目录")
	}
	for _, file := range files {
		if strings.HasPrefix(file.Name(), ".drill-") {
			return errors.New("发现未清理的演练目录，请 DBA 核实临时进程与数据后再重试")
		}
	}
	var token [10]byte
	rand.Read(token[:])
	suffix := hex.EncodeToString(token[:])
	temp := filepath.Join(dir, ".drill-"+suffix)
	if trialDirectory(temp) != nil {
		return errors.New("无法创建受限演练目录")
	}
	data := filepath.Join(temp, "data")
	started := false
	defer func() {
		if started {
			if t.pg.run("pg_ctl", pgTarget{}, time.Minute, nil, "-D", data, "-w", "-t", "40", "-m", "fast", "stop") != nil {
				err = errors.New("临时实例未确认关闭，已保留受限目录。请 DBA 核对 .drill- 目录与进程，切勿重试")
				return
			}
		}
		if !normalTree(temp) || os.RemoveAll(temp) != nil {
			err = errors.New("演练目录清理失败，请 DBA 核对受限目录")
		}
	}()
	login := "admin_" + suffix
	owner := "owner_" + suffix
	name := "trial_" + suffix
	secret, pw := randomText(32), filepath.Join(temp, "init.txt")
	if os.WriteFile(pw, []byte(secret+"\n"), 0600) != nil {
		return errors.New("无法生成临时凭据")
	}
	t.log("准备独立临时数据库，仅使用回环地址")
	if t.pg.run("initdb", pgTarget{}, 2*time.Minute, nil, "-D", data, "-U", login, "--auth=scram-sha-256", "--pwfile="+pw, "--no-locale", "--encoding=UTF8") != nil {
		return errors.New("临时实例初始化失败，请检查本机 PostgreSQL 16 服务端工具与目录权限")
	}
	ln, e := net.Listen("tcp4", "127.0.0.1:0")
	if e != nil {
		return errors.New("无法分配本地演练端口")
	}
	port := fmt.Sprint(ln.Addr().(*net.TCPAddr).Port)
	conf := "port = " + port + "\nlisten_addresses = '127.0.0.1'\nunix_socket_directories = ''\n"
	e = os.WriteFile(filepath.Join(data, "postgresql.auto.conf"), []byte(conf), 0600)
	ln.Close()
	if e != nil {
		return errors.New("无法限定临时实例的连接范围")
	}
	started = true
	if e = t.pg.run("pg_ctl", pgTarget{}, time.Minute, nil, "-D", data, "-l", filepath.Join(temp, "startup.log"), "-w", "-t", "40", "start"); e != nil {
		return e
	}
	pass := filepath.Join(temp, "pgpass")
	other := randomText(32)
	if writeNew(pass, "127.0.0.1:"+port+":postgres:"+login+":"+secret+"\n127.0.0.1:"+port+":"+name+":"+owner+":"+other+"\n") != nil {
		return errors.New("生成演练连接失败")
	}
	db := pgTarget{"127.0.0.1", port, "postgres", login, pass}
	id, e := t.pg.query(db, "SELECT current_setting('data_directory') WHERE current_user='"+login+"' AND current_setting('server_version_num')::int/10000=16 AND NOT pg_is_in_recovery()")
	if e != nil || !same(id, data) {
		return errors.New("临时实例身份不符，已拦截恢复")
	}
	// Set the generated password over stdin. Never put it on the command line.
	if e = t.pg.input("psql", db, time.Minute, io.Discard, strings.NewReader("CREATE ROLE "+owner+" LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD '"+other+"';\n"), "-X", "-w", "-v", "ON_ERROR_STOP=1"); e != nil {
		return e
	}
	if e = t.pg.run("createdb", db, time.Minute, nil, "-w", "-T", "template0", "-O", owner, name); e != nil {
		return e
	}
	db.db = name
	db.user = owner
	empty, e := t.pg.query(db, "SELECT current_database() WHERE current_user='"+owner+"' AND NOT (SELECT rolsuper FROM pg_roles WHERE rolname=current_user) AND NOT EXISTS (SELECT 1 FROM pg_namespace WHERE nspname NOT LIKE 'pg_%' AND nspname NOT IN ('public','information_schema')) AND NOT EXISTS (SELECT 1 FROM pg_class WHERE relnamespace='public'::regnamespace)")
	if e != nil || empty != name {
		return errors.New("无法确认独立空库，已拦截恢复")
	}
	t.log("临时实例与空库已核实，按普通账号权限演练还原")
	file, e := os.Open(a.file(dir))
	if e != nil {
		return errors.New("演练归档已不可读")
	}
	defer file.Close()
	h := sha256.New()
	n, e := io.Copy(h, file)
	if e != nil || n != a.Size || hex.EncodeToString(h.Sum(nil)) != a.Hash {
		return errors.New("演练前归档不一致")
	}
	if _, e = file.Seek(0, 0); e != nil {
		return errors.New("无法读取演练归档")
	}
	if e = t.pg.input("pg_restore", db, 3*time.Hour, nil, file, "-w", "--exit-on-error", "--no-owner", "--no-privileges", "--format=custom", "--dbname="+name); e != nil {
		return errors.New("临时还原未通过，请 DBA 核实归档、扩展依赖与空间")
	}
	result, e := t.pg.query(db, "SELECT current_database() WHERE to_regclass('app.mr_patient') IS NOT NULL AND EXISTS (SELECT 1 FROM app.flyway_schema_history WHERE success) AND NOT EXISTS (SELECT 1 FROM app.flyway_schema_history WHERE NOT success)")
	if e != nil || result != name {
		return errors.New("还原后未核实 MRR 病案表与迁移记录")
	}
	return nil
}
