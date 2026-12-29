package main

import (
	"errors"
	"os"
	"path/filepath"
	"time"
)

func databaseFinding(e error) Finding {
	f := Finding{Code: "DB-01", Name: "上次数据库验证", Level: "fail", Page: "deploy"}
	switch {
	case e == nil:
		f.Level = "ok"
		f.Detail = "PostgreSQL 16、表和权限检查通过"
		f.Page = ""
	case errors.Is(e, errDBTables):
		f.Detail = "检测到已有数据表或物化视图"
		f.Advice = "停止首装，按升级或迁移规程核对已有数据。"
	case errors.Is(e, errDBAccess):
		f.Detail = "架构权限不足"
		f.Advice = "请数据库管理员核对创建或使用应用架构的权限。"
	case errors.Is(e, errDBVersion):
		f.Detail = "数据库版本不匹配"
		f.Advice = "请核对目标是否为 PostgreSQL 16。"
	case errors.Is(e, errDBSystem):
		f.Detail = "不能使用系统库"
		f.Advice = "请准备独立的业务空库。"
	default:
		f.Detail = "未能完成只读验证"
		f.Advice = "核实 JDK、驱动、网络、凭据和数据库可用性。"
	}
	f.Detail += "（" + time.Now().Format("15:04:05") + "）"
	return f
}

// This is the only extra operation that contacts a database. It requires
// a separate native confirmation and never calls the installer or migrator.
func (l *Live) ValidateDatabase(root, hash string, input map[string]string) (Finding, error) {
	defer clear(input)
	if !l.busy.TryLock() {
		return Finding{}, errBusy
	}
	defer l.busy.Unlock()
	l.dbResult = Finding{}
	t := l.job
	inst, ok := t.pc.(installer)
	if !ok || !t.pc.admin() || !same(root, t.root) || !noServices(t.pc) || !freshTarget(root) {
		return Finding{}, errors.New("仅限管理员在全新服务器和未创建的目标目录验证")
	}
	if t.chosen.Path == "" || len(hash) != 64 || hash != t.chosen.Hash {
		return Finding{}, errors.New("请重新校验可信的完整 ZIP")
	}
	if len(input) != 4 {
		return Finding{}, errors.New("仅接受 JDK、数据库连接地址、用户及口令")
	}
	for _, f := range formFields {
		switch f.key {
		case javaKey, jdbcKey, dbUser, dbPass:
			if input[f.key] == "" {
				return Finding{}, errors.New("请填写 " + f.title)
			}
			if _, e := f.check(input[f.key]); e != nil {
				return Finding{}, e
			}
		}
	}
	if !t.confirm("仅执行数据库只读验证\n\n目标    " + input[jdbcKey] + "\nJDK    " + input[javaKey] + "\n离线包 SHA-256\n" + hash + "\n\n请核对授权、连接目标、受信任的 JDK 和发布摘要。将使用包内 JDBC 驱动登录，检查 PostgreSQL 16、非系统架构内的表、物化视图和 app 架构权限。不读取业务记录，不安装或迁移。\n\n确认验证吗？") {
		return Finding{}, nil
	}
	release, e := t.pc.lock()
	if e != nil {
		return Finding{}, e
	}
	defer release()
	if !noServices(t.pc) || !freshTarget(root) || !t.pc.admin() {
		return Finding{}, errors.New("环境已变化，请重新检查")
	}
	if e = inst.preflight(t.root, input[javaKey]); e != nil {
		return Finding{}, e
	}
	parent := filepath.Dir(t.root)
	if t.pc.disk(parent) < uint64(t.chosen.Size)+(512<<20) {
		return Finding{}, errors.New("无法确认解包所需空间和 512 MiB 余量")
	}
	tmp := filepath.Join(parent, ".mrr-db-check-"+randomText(12))
	if newPrivateDir(tmp) != nil {
		return Finding{}, errors.New("无法创建受限临时目录")
	}
	defer os.RemoveAll(tmp)
	if e = t.verifyInstallPackage(tmp); e != nil {
		return Finding{}, e
	}
	t.log("只读核对 PostgreSQL 版本、已有表和架构权限")
	l.dbResult = databaseFinding(inst.database(input[javaKey], filepath.Join(tmp, "package"), tmp, input))
	return l.dbResult, nil
}
