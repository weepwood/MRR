package main

import (
	"context"
	"crypto/sha256"
	"encoding/binary"
	"errors"
	"fmt"
	w "golang.org/x/sys/windows"
	"mrr.local/manager/internal/pgdist"
	"os"
	"os/exec"
	"path/filepath"
	"strconv"
	"strings"
	"time"
	"unsafe"
)

const pgFolder = "MRR-PostgreSQL-16.16"
const singleService = "MRR-PostgreSQL16"
const singleAccount = `NT SERVICE\MRR-PostgreSQL16`
const localMode = "--local-wal"

func pgBin(base string) string {
	if plainDir(filepath.Join(base, pgFolder, "bin")) {
		return filepath.Join(base, pgFolder, "bin")
	}
	return filepath.Join(base, "PostgreSQL", "16", "bin")
}
func installTools(confirm func(string) bool) (pgTools, error) {
	var p pgTools
	base, e := w.KnownFolderPath(w.FOLDERID_ProgramFiles, 0)
	if e != nil || !normalTree(base) || singlePayload == nil {
		return p, errRuntime
	}
	target := filepath.Join(base, pgFolder)
	data, e := singlePayload()
	if e != nil {
		return p, errRuntime
	}
	if absentLocal(target) {
		tmp := target + "-" + newID()
		if os.Mkdir(tmp, 0755) != nil {
			return p, errRuntime
		}
		defer os.RemoveAll(tmp)
		if materializePG(data, tmp, true) != nil || !absentLocal(target) || os.Rename(tmp, target) != nil {
			return p, errRuntime
		}
	} else if materializePG(data, target, false) != nil {
		return p, errRuntime
	}
	p.bin = filepath.Join(target, "bin")
	if p.run("psql", pgTarget{}, 10*time.Second, nil, "--version") == nil && p.run("postgres", pgTarget{}, 10*time.Second, nil, "--version") == nil {
		return p, nil
	}
	// Optional hospital-provided prerequisite. Never fetch or execute an unverified sidecar.
	need := errors.New("无法运行 PG16。请核实 Microsoft Visual C++ x64 运行库，将匹配的 VC_redist.x64.exe 放在管理器旁后重试")
	exe, e := os.Executable()
	if e != nil {
		return p, need
	}
	path := filepath.Join(filepath.Dir(exe), "VC_redist.x64.exe")
	fi, e := os.Lstat(path)
	if e != nil || !fi.Mode().IsRegular() || fi.Size() > 64<<20 {
		return p, need
	}
	raw, e := os.ReadFile(path)
	b := string(raw)
	if e != nil || fmt.Sprintf("%x", sha256.Sum256([]byte(b))) != pgdist.VC || !confirm("PG16 工具无法启动。是否使用已核对摘要的 Microsoft Visual C++ x64 离线安装程序？不会自动重启系统。") {
		return p, need
	}
	tmp := filepath.Join(base, "MRR-VC-"+newID())
	if newPrivateDir(tmp) != nil {
		return p, need
	}
	defer os.RemoveAll(tmp)
	path = filepath.Join(tmp, "VC_redist.x64.exe")
	if writeNew(path, b) != nil {
		return p, need
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Minute)
	defer cancel()
	c := exec.CommandContext(ctx, path, "/install", "/passive", "/norestart")
	c.Dir = tmp
	if c.Run() != nil || p.run("psql", pgTarget{}, 10*time.Second, nil, "--version") != nil || p.run("postgres", pgTarget{}, 10*time.Second, nil, "--version") != nil {
		return p, need
	}
	return p, nil
}

// A saved address is not sufficient to identify a database listener. Check
// the Windows owner and the actual process image before supplying a secret.
func pgListener(port string) (uint32, bool) {
	rows, ok := listenerTable(w.AF_INET)
	if !ok || len(rows) < 4 {
		return 0, false
	}
	n := int(binary.LittleEndian.Uint32(rows))
	if n > (len(rows)-4)/24 {
		return 0, false
	}
	var pid uint32
	for i := 0; i < n; i++ {
		row := rows[4+i*24:]
		if strconv.Itoa(int(binary.BigEndian.Uint16(row[8:]))) != port {
			continue
		}
		addr := binary.LittleEndian.Uint32(row[4:])
		if addr != 0 && addr != 0x0100007f {
			continue
		}
		id := binary.LittleEndian.Uint32(row[20:])
		if pid != 0 && id != pid {
			return 0, false
		}
		pid = id
	}
	if pid == 0 {
		return 0, false
	}
	h, e := w.OpenProcess(w.PROCESS_QUERY_LIMITED_INFORMATION, false, pid)
	if e != nil {
		return 0, false
	}
	defer w.CloseHandle(h)
	buf := make([]uint16, 32768)
	size := uint32(len(buf))
	if w.QueryFullProcessImageName(h, 0, &buf[0], &size) != nil {
		return 0, false
	}
	path := w.UTF16ToString(buf)
	if !strings.EqualFold(filepath.Base(path), "postgres.exe") || !normalTree(filepath.Dir(path)) {
		return 0, false
	}
	// Match the service or one of its descendants. Reject standalone impostors.
	ok = false
	e = postgresServices(func(name string, root uint32) {
		if root == 0 || ok {
			return
		}
		if root == pid {
			ok = true
			return
		}
		handles, err := processTree(root, w.PROCESS_QUERY_LIMITED_INFORMATION)
		if err != nil {
			return
		}
		defer closeAll(handles)
		for _, h := range handles {
			if x, e := w.GetProcessId(h); e == nil && x == pid {
				ok = true
			}
		}
	})
	return pid, e == nil && ok
}
func postgresServices(visit func(string, uint32)) error {
	scm, e := w.OpenSCManager(nil, nil, w.SC_MANAGER_ENUMERATE_SERVICE)
	if e != nil {
		return e
	}
	defer w.CloseServiceHandle(scm)
	b := make([]byte, 256<<10)
	var size, count, resume uint32
	if e = w.EnumServicesStatusEx(scm, 0, w.SERVICE_WIN32, w.SERVICE_STATE_ALL, &b[0], uint32(len(b)), &size, &count, &resume, nil); e != nil {
		return e
	}
	for _, x := range unsafe.Slice((*w.ENUM_SERVICE_STATUS_PROCESS)(unsafe.Pointer(&b[0])), count) {
		name := w.UTF16PtrToString(x.ServiceName)
		if strings.Contains(strings.ToLower(name), "postgres") || strings.Contains(strings.ToLower(w.UTF16PtrToString(x.DisplayName)), "postgres") {
			visit(name, x.ServiceStatusProcess.ProcessId)
		}
	}
	return nil
}

func withLogin(db pgTarget, user, pass string, fn func(pgTarget) error) error {
	if !vaultName.MatchString(user) || pass == "" || len(pass) > 1024 || strings.ContainsAny(pass, "\r\n\x00") {
		return pgLogin
	}
	db.user = user
	file := filepath.Join(filepath.Dir(db.passfile), "login-"+newID()+".tmp")
	if writeNew(file, passLine(localDB, db, user, pass)) != nil {
		return vaultAccess
	}
	defer os.Remove(file)
	db.passfile = file
	return fn(db)
}
func (l *Live) LocalDatabase(root, op, token, user, password string) (LocalReport, error) {
	var r LocalReport
	if !l.busy.TryLock() {
		return r, errBusy
	}
	defer l.busy.Unlock()
	t := l.job
	if !same(root, t.root) || !t.editAllowed() || reviewBlocked(root) || !vaultDir(filepath.Join(root, "secrets")) {
		return r, pgRefused
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return r, e
	}
	defer unlock()
	db, e := localTarget(root)
	if e != nil {
		return r, e
	}
	r.Database = db.db
	r.Port = db.port
	if op == "identify" {
		return r, nil
	}
	pair, e := readPair(root)
	if e != nil {
		return r, e
	}
	pid, ok := pgListener(db.port)
	if !ok {
		return r, errors.New("未核实本机 PostgreSQL 服务与端口归属。请检查数据库服务，勿重新安装")
	}
	prev := l.singleProof
	l.singleProof = localProof{}
	if op == "check" {
		if !t.confirm("核实本机 " + db.db + " · 127.0.0.1:" + db.port + "？将准备并校验内置 PG16 工具，使用已保存的本机凭据只读检查。不会重启或修改数据库。") {
			return r, errors.New("已取消")
		}
	} else if op == "authorize" {
		age := time.Since(prev.At)
		if prev.Root != root || prev.Pair != pair.digest() || prev.PID != pid || token == "" || token != prev.Report.Token || age < 0 || age > 5*time.Minute {
			return r, errors.New("请重新检查同一实例并在五分钟内确认")
		}
		if !t.confirm("为本机 " + db.db + " 创建专用权限？\n确认此集群仅用于 MRR，已获授权、有独立副本。将创建本机物理复制账号，可读取整个集群和统计信息。缺少运维账号时同时新建巡检和逻辑备份账号。保留已有角色、业务表及监听设置，不重启。\n管理员密码仅用于本次，专用凭据保存在受限 secrets 目录。") {
			return r, errors.New("已取消")
		}
	} else {
		return r, pgRefused
	}
	p, e := installTools(t.confirm)
	if e != nil {
		return r, e
	}
	l.job.pg = p
	if now, err := readPair(root); err != nil || now != pair || !t.editAllowed() {
		return r, pgRefused
	}
	if now, ok := pgListener(db.port); !ok || now != pid {
		return r, pgRefused
	}
	if op == "authorize" {
		parts := jdbcPattern.FindStringSubmatch(parseProps(pair.prod).values[jdbcKey])
		if parts == nil {
			return r, pgRefused
		}
		e = withLogin(db, user, password, func(admin pgTarget) error { return p.authorize(db, admin, parts[1], dutyActor(), prev.Report) })
		if e != nil {
			return r, e
		}
		return p.managerProbe(db)
	}
	if !absentLocal(db.passfile) || !absentLocal(filepath.Join(root, "secrets", bindingFile)) {
		return p.managerProbe(db)
	}
	a, b := parseProps(pair.prod).values, parseProps(pair.secret).values
	e = withLogin(db, or(b[dbUser], a[dbUser]), or(b[dbPass], a[dbPass]), func(app pgTarget) error { var err error; r, err = p.overview(app); return err })
	if e == nil && r.Notice == "" {
		r.Token = randomText(30)
		l.singleProof = localProof{r, root, pair.digest(), pid, time.Now()}
	}
	return r, e
}

func singleDataDir(path string) error {
	u, e := w.GetCurrentProcessToken().GetTokenUser()
	if e != nil {
		return e
	}
	sid, _, _, e := w.LookupSID("", singleAccount)
	if e != nil {
		return e
	}
	// initdb on Windows drops its Administrators SID. Only this original
	// installer, the dedicated virtual service account and local admins have access.
	sd, e := w.SecurityDescriptorFromString("O:BAG:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)(A;OICI;FA;;;" + u.User.Sid.String() + ")(A;OICI;FA;;;" + sid.String() + ")")
	if e != nil {
		return e
	}
	sa := &w.SecurityAttributes{SecurityDescriptor: sd}
	sa.Length = uint32(unsafe.Sizeof(*sa))
	return w.CreateDirectory(ptr(path), sa)
}

func (pc windowsPC) provision16(t task, v values) (func() error, error) {
	dir := v[dataVolume] + `:\MRR-Data`
	port := v[newPort]
	conflict := errors.New("已有 PostgreSQL 服务、数据目录或占用端口。保留现场，请使用已有数据库入口")
	found := false
	if !noServices(pc) || !freshTarget(t.root) || same(dir, t.root) || !freshTarget(dir) || !fixedNTFS(dir) || pc.testPort(port, false) != portFree || postgresServices(func(_ string, _ uint32) { found = true }) != nil || found {
		return nil, conflict
	}
	if pc.disk(filepath.Dir(dir)) < 4<<30 {
		return nil, errors.New("数据盘至少需 4 GiB 可用空间，请预留业务增长空间")
	}
	p, e := installTools(t.confirm)
	if e != nil {
		return nil, e
	}
	base := filepath.Dir(filepath.Dir(p.bin))
	private := filepath.Join(base, "MRR-PG16-Access")
	if !absentLocal(private) || !freshTarget(dir) || pc.testPort(port, false) != portFree || !noServices(pc) || !freshTarget(t.root) {
		return nil, conflict
	}
	if newPrivateDir(private) != nil {
		return nil, vaultAccess
	}
	master := randomText(40)
	if writeNew(filepath.Join(private, "postgres-recovery.txt"), master+"\n") != nil {
		return nil, vaultAccess
	}
	if saveVault(private, "setup.json", map[string]string{"actor": dutyActor(), "root": t.root, "dir": dir, "port": port, "time": time.Now().Format(time.DateTime)}) != nil {
		return nil, vaultAccess
	}
	fail := errors.New("新库初始化中断，已保留新服务及受限现场。请核对 Windows 服务与 MRR-PG16-Access，禁止重复初始化")
	scm, e := w.OpenSCManager(nil, nil, w.SC_MANAGER_CREATE_SERVICE)
	if e != nil {
		return nil, fail
	}
	defer w.CloseServiceHandle(scm)
	data := filepath.Join(dir, "data")
	ctl := filepath.Join(p.bin, "pg_ctl.exe")
	command := `"` + ctl + `" runservice -N "` + singleService + `" -D "` + data + `" -w -t 90`
	h, e := w.CreateService(scm, ptr(singleService), ptr("MRR PostgreSQL 16"), w.SERVICE_START|w.SERVICE_QUERY_STATUS|w.SERVICE_CHANGE_CONFIG, w.SERVICE_WIN32_OWN_PROCESS, w.SERVICE_DEMAND_START, w.SERVICE_ERROR_NORMAL, ptr(command), nil, nil, nil, ptr(singleAccount), nil)
	if e != nil {
		return nil, fail
	}
	defer w.CloseServiceHandle(h)
	if singleDataDir(dir) != nil {
		return nil, fail
	}
	temp := filepath.Join(base, "MRR-Init-"+newID())
	if trialDirectory(temp) != nil {
		return nil, fail
	}
	defer os.RemoveAll(temp)
	pw := filepath.Join(temp, "init.pw")
	if os.WriteFile(pw, []byte(master+"\n"), 0600) != nil {
		return nil, fail
	}
	t.log("初始化专用数据库，仅监听本机，注册独立 PostgreSQL 服务")
	e = p.run("initdb", pgTarget{}, 3*time.Minute, nil, "-D", data, "-U", "postgres", "--no-locale", "-E", "UTF8", "--data-checksums", "--auth=scram-sha-256", "--pwfile="+pw)
	if os.Remove(pw) != nil || e != nil {
		return nil, fail
	}
	f, e := os.OpenFile(filepath.Join(data, "postgresql.conf"), os.O_WRONLY|os.O_APPEND, 0600)
	if e != nil {
		return nil, fail
	}
	_, e = fmt.Fprintf(f, "\nlisten_addresses = '127.0.0.1'\nport = %s\nwal_level = replica\nwal_keep_size = '128MB'\nshared_preload_libraries = 'pg_stat_statements'\npassword_encryption = 'scram-sha-256'\n", port)
	if f.Close() != nil || e != nil || pc.testPort(port, false) != portFree || w.StartService(h, 0, nil) != nil {
		return nil, fail
	}
	until := time.Now().Add(100 * time.Second)
	for {
		st, e := status(h)
		if e != nil || time.Now().After(until) || st.CurrentState == w.SERVICE_STOPPED {
			return nil, fail
		}
		if st.CurrentState == w.SERVICE_RUNNING {
			break
		}
		time.Sleep(400 * time.Millisecond)
	}
	if _, ok := pgListener(port); !ok {
		return nil, fail
	}
	db := pgTarget{localDB, port, "postgres", "postgres", filepath.Join(private, "access")}
	e = withLogin(db, "postgres", master, func(admin pgTarget) error {
		path, e := p.safeSQL(admin, "SHOW data_directory;")
		if e != nil || !same(path, data) {
			return fail
		}
		return p.createAppDB(admin, v[dbPass])
	})
	if e != nil {
		return nil, fail
	}
	db.db = "imgapi"
	if withLogin(db, "postgres", master, p.prepareExtensions) != nil {
		return nil, fail
	}
	if w.ChangeServiceConfig(h, w.SERVICE_NO_CHANGE, w.SERVICE_AUTO_START, w.SERVICE_NO_CHANGE, nil, nil, nil, nil, nil, nil, nil) != nil {
		return nil, fail
	}
	return func() error {
		dest, e := localTarget(t.root)
		if e != nil {
			return e
		}
		return withLogin(dest, "postgres", master, func(admin pgTarget) error {
			status, e := p.overview(admin)
			if e != nil {
				return e
			}
			return p.authorize(dest, admin, localDB, dutyActor(), status)
		})
	}, nil
}

// IOCTL_VOLUME_GET_VOLUME_DISK_EXTENTS. One extent is usual; a spanned
// volume, virtual disk or unreadable mapping cannot prove independence.
func diskNumber(drive string) (uint32, bool) {
	if len(drive) != 1 || drive[0] < 'C' || drive[0] > 'Z' {
		return 0, false
	}
	h, e := w.CreateFile(ptr(`\\.\`+drive+":"), 0, w.FILE_SHARE_READ|w.FILE_SHARE_WRITE, nil, w.OPEN_EXISTING, 0, 0)
	if e != nil {
		return 0, false
	}
	defer w.CloseHandle(h)
	var b [32]byte
	var n uint32
	if w.DeviceIoControl(h, 0x00560000, nil, 0, &b[0], uint32(len(b)), &n, nil) != nil || n < 32 || binary.LittleEndian.Uint32(b[:]) != 1 {
		return 0, false
	}
	return binary.LittleEndian.Uint32(b[8:]), true
}
func volumeNote(src, dst string) string {
	a, ok := diskNumber(src)
	b, yes := diskNumber(dst)
	if src == dst || ok && yes && a == b {
		return "数据库与备份位于同一磁盘，磁盘故障可能同时损坏两者。建议更换备份盘。"
	}
	if !ok || !yes {
		return "无法确认是否为独立磁盘，请核查实际存储位置。"
	}
	return "系统显示为不同磁盘，仍请另存离线副本。"
}
func recommendVolume(src string) string {
	var choice string
	var max uint64
	id, known := diskNumber(src)
	for c := 'C'; c <= 'Z'; c++ {
		d := string(c)
		root := d + `:\`
		if !fixedNTFS(root + "MRR-LocalVault") {
			continue
		}
		free := (windowsPC{}).disk(root)
		if other, ok := diskNumber(d); ok && known && other != id {
			free += 1 << 62
		}
		if free > max {
			choice = d
			max = free
		}
	}
	return or(choice, "D")
}

func (windowsPC) localTools() pgTools {
	base, e := w.KnownFolderPath(w.FOLDERID_ProgramFiles, 0)
	if e != nil {
		return pgTools{}
	}
	return pgTools{bin: pgBin(base)}
}
