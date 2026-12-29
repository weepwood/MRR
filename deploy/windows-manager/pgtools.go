package main

import (
	"bytes"
	"context"
	"errors"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"runtime"
	"strings"
	"time"
)

// The bridge never accepts an executable, command, password or database
// address. Take the destination only from the loaded instance and use a
// separately provisioned PostgreSQL password file scoped to that instance.
type pgTools struct{ bin string }
type pgTarget struct{ host, port, db, user, passfile string }

func (t task) target(role string) (pgTarget, error) {
	if role != "mrr_ops_read" && role != "mrr_ops_backup" {
		return pgTarget{}, errors.New("非受管数据库账号")
	}
	p, e := readPair(t.root)
	if e != nil {
		return pgTarget{}, e
	}
	if pendingState(t.root) != "" {
		id, err := readRegular(filepath.Join(t.root, "secrets", "manager-before-restart.txt"), 64)
		original, b := verifyBackup(t.root, id)
		if err != nil || !b.Valid || pendingState(t.root) != "配置待重启" {
			return pgTarget{}, errors.New("无法确认当前运行实例连接目标，请先核对重启前的配置")
		}
		p = original
	}
	return t.databaseTarget(p, role)
}
func (t task) databaseTarget(p configPair, role string) (pgTarget, error) {
	url := parseProps(p.prod).values[jdbcKey]
	parts := jdbcPattern.FindStringSubmatch(url)
	if parts == nil || dbAddress(url) == "" || strings.HasPrefix(parts[1], "-") || strings.HasPrefix(parts[3], "-") || parseProps(p.secret).values[jdbcKey] != "" {
		return pgTarget{}, errors.New("无法唯一确定标准 JDBC 目标，请核实配置")
	}
	switch strings.ToLower(parts[3]) {
	case "postgres", "template0", "template1":
		return pgTarget{}, errors.New("不允许连接系统库")
	}
	target := pgTarget{parts[1], or(parts[2], "5432"), parts[3], role, filepath.Join(t.root, "secrets", "manager.pgpass")}
	if !privatePath(target.passfile, false) {
		return pgTarget{}, errors.New("请核实 DBA 提供的受限 manager.pgpass 文件及其权限")
	}
	return target, nil
}
func (p pgTools) tool(name string) (string, error) {
	if runtime.GOOS == "windows" {
		name += ".exe"
	}
	path := filepath.Join(p.bin, name)
	fi, e := os.Lstat(path)
	if !filepath.IsAbs(p.bin) || !normalTree(p.bin) || e != nil || !fi.Mode().IsRegular() {
		return "", errors.New("未找到受信任的 PostgreSQL 16 客户端目录或工具")
	}
	return path, nil
}

type boundedOutput struct{ buf bytes.Buffer }

func (b *boundedOutput) Write(p []byte) (int, error) {
	if b.buf.Len()+len(p) > 65536 {
		return 0, errors.New("数据库返回内容超限")
	}
	return b.buf.Write(p)
}

var pg16Version = regexp.MustCompile(`\(PostgreSQL\) 16\.([0-9]+)`)

func (p pgTools) command(ctx context.Context, path string, db pgTarget, args ...string) *exec.Cmd {
	c := exec.CommandContext(ctx, path, args...)
	hideCommand(c)
	c.Dir = filepath.Dir(path)
	c.Env = []string{"PGCONNECT_TIMEOUT=5", "PGCLIENTENCODING=UTF8", "PGAPPNAME=MRR-Manager", "LC_ALL=C"}
	for _, k := range []string{"SYSTEMROOT", "WINDIR", "TEMP", "TMP", "TMPDIR"} {
		if v := os.Getenv(k); v != "" {
			c.Env = append(c.Env, k+"="+v)
		}
	}
	if db.host != "" {
		c.Env = append(c.Env, "PGHOST="+db.host, "PGPORT="+db.port, "PGDATABASE="+db.db, "PGUSER="+db.user, "PGPASSFILE="+db.passfile)
	}
	return c
}
func (p pgTools) run(name string, db pgTarget, budget time.Duration, stdout io.Writer, args ...string) error {
	return p.input(name, db, budget, stdout, nil, args...)
}
func (p pgTools) input(name string, db pgTarget, budget time.Duration, stdout io.Writer, stdin io.Reader, args ...string) error {
	if (db.user == "mrr_ops_read" || db.user == "mrr_ops_backup") && (!privatePath(db.passfile, false) || !exactPass(db)) {
		return errors.New("请 DBA 为目标和专用账号配置精确的受限口令记录")
	}
	path, e := p.tool(name)
	if e != nil {
		return e
	}
	ctx, cancel := context.WithTimeout(context.Background(), budget)
	defer cancel()
	var b boundedOutput
	check := p.command(ctx, path, pgTarget{}, "--version")
	check.Stdout = &b
	if check.Run() != nil || !pg16Version.MatchString(b.buf.String()) {
		return errors.New("要求 PostgreSQL 16 客户端")
	}
	cmd := p.command(ctx, path, db, args...)
	cmd.Stdout = stdout
	cmd.Stdin = stdin
	if cmd.Run() != nil {
		if ctx.Err() != nil {
			return errors.New("数据库操作超时，请核实实例、容量和网络")
		}
		return errors.New("数据库工具未完成，请核实版本、授权、归档及磁盘空间")
	}
	return nil
}
func (p pgTools) query(target pgTarget, sql string) (string, error) {
	var b boundedOutput
	e := p.run("psql", target, 16*time.Second, &b, "-X", "-w", "-qAt", "-v", "ON_ERROR_STOP=1", "-c", "BEGIN READ ONLY; SET LOCAL statement_timeout='10s'; SET LOCAL search_path=pg_catalog; SET LOCAL row_security=off; "+sql+"; COMMIT")
	if e != nil {
		return "", e
	}
	return strings.TrimSpace(b.buf.String()), nil
}
