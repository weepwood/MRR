package main

import (
	"archive/zip"
	"context"
	"errors"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

// A source-file launch on the site's JDK uses only the JDBC driver from the
// verified JAR. Credentials travel over stdin, never via a URL, argv or file.
const probeSource = `import java.io.*;
import java.sql.*;
import java.nio.charset.StandardCharsets;
class MrrDatabaseCheck {
    public static void main(String[] args) {
        try (var in = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            DriverManager.setLoginTimeout(8);
            try (var db = DriverManager.getConnection(in.readLine(), in.readLine(), in.readLine())) {
                if (db.getMetaData().getDatabaseMajorVersion() != 16) System.exit(21);
                if (java.util.Set.of("postgres", "template0", "template1").contains(db.getCatalog())) System.exit(25);
                db.setReadOnly(true);
                db.setAutoCommit(false);
                try (var q = db.createStatement()) {
                    q.setQueryTimeout(8);
                    try (var r = q.executeQuery(
                          "select exists(select 1 from pg_catalog.pg_class t join pg_catalog.pg_namespace n on n.oid=t.relnamespace "
                        + "where n.nspname <> 'information_schema' and left(n.nspname,3)<>'pg_' and t.relkind in ('r','p','f','m')), "
                        + "case when to_regnamespace('app') is null then has_database_privilege(current_database(),'CREATE') "
                        + "else has_schema_privilege('app','USAGE') and has_schema_privilege('app','CREATE') end")) {
                        if (!r.next()) System.exit(22);
                        if (r.getBoolean(1)) System.exit(23);
                        if (!r.getBoolean(2)) System.exit(24);
                    }
                }
                db.rollback();
            }
        } catch (Exception ignored) { System.exit(22); }
    }
}
`

var driverName = regexp.MustCompile(`^BOOT-INF/lib/postgresql-[0-9]+(\.[0-9]+)+\.jar$`)

func unpackDriver(jar, dest string) error {
	missing := errors.New("需包含唯一 PostgreSQL JDBC 驱动的完整 MRR 应用包")
	z, e := zip.OpenReader(jar)
	if e != nil {
		return missing
	}
	defer z.Close()
	var match *zip.File
	for _, f := range z.File {
		if !driverName.MatchString(f.Name) {
			continue
		}
		if match != nil || !f.Mode().IsRegular() || f.UncompressedSize64 == 0 || f.UncompressedSize64 > 8<<20 {
			return missing
		}
		match = f
	}
	if match == nil {
		return missing
	}
	stream, e := match.Open()
	if e != nil {
		return missing
	}
	defer stream.Close()
	data, e := io.ReadAll(io.LimitReader(stream, 8<<20+1))
	if e != nil || len(data) != int(match.UncompressedSize64) {
		return missing
	}
	return writeNew(dest, string(data))
}

func checkDatabase(java, stage, tmp string, v values) error {
	driver := filepath.Join(tmp, "postgresql.jar")
	if e := unpackDriver(filepath.Join(stage, "backend/mrr-backend.jar"), driver); e != nil {
		return e
	}
	src := filepath.Join(tmp, "MrrDatabaseCheck.java")
	if e := writeNew(src, probeSource); e != nil {
		return e
	}
	ctx, cancel := context.WithTimeout(context.Background(), 35*time.Second)
	defer cancel()
	cmd := exec.CommandContext(ctx, java, "-Dfile.encoding=UTF-8", "-cp", driver, src)
	cmd.Dir = tmp
	cmd.Stdin = io.MultiReader(strings.NewReader(v[jdbcKey]+"\n"), strings.NewReader(v[dbUser]+"\n"), strings.NewReader(v[dbPass]+"\n"))
	hideCommand(cmd)
	cmd.Env = []string{}
	for _, entry := range os.Environ() {
		key, _, _ := strings.Cut(entry, "=")
		switch strings.ToUpper(key) {
		case "SYSTEMROOT", "WINDIR", "PATH", "TEMP", "TMP", "TMPDIR", "USERPROFILE", "HOME", "LOCALAPPDATA":
			cmd.Env = append(cmd.Env, entry)
		}
	}
	if cmd.Run() == nil {
		return nil
	}
	if cmd.ProcessState != nil {
		switch cmd.ProcessState.ExitCode() {
		case 21:
			return errDBVersion
		case 23:
			return errDBTables
		case 25:
			return errDBSystem
		case 24:
			return errDBAccess
		}
	}
	return errors.New("数据库只读预检失败，请核对 JDK、网络、库名与凭据。未启动应用")
}

var errDBVersion = errors.New("需要 PostgreSQL 16，请复核目标数据库版本")
var errDBTables = errors.New("非系统架构已有数据表或物化视图。全新安装仅接受空库，已有实例请按迁移或升级规程处理")
var errDBSystem = errors.New("请使用 MRR 专用空库，禁止使用 PostgreSQL 自带数据库")
var errDBAccess = errors.New("数据库角色缺少创建或使用 app 架构的权限")
