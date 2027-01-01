package main

import (
	"encoding/xml"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"slices"
	"strings"
)

const firstInstall = "一键安装"
const saveConfig = "保存配置"
const rotationTask = "MRR-Nginx-Log-Rotation"

type installer interface {
	preflight(string, string) error
	database(string, string, string, values) error
	register(string, string) error
	rotation(string) error
}

func noServices(p machine) bool {
	return p.service(backend).state == "未安装" && p.service(gateway).state == "未安装"
}
func freshTarget(path string) bool {
	_, e := os.Lstat(path)
	return errors.Is(e, os.ErrNotExist) && normalTree(filepath.Dir(path))
}

func (t task) install(v values) (err error) {
	inst, ok := t.pc.(installer)
	if !ok || !t.pc.admin() {
		return errors.New("全新安装需要管理员权限")
	}
	unlock, e := t.pc.lock()
	if e != nil {
		return e
	}
	defer unlock()
	if !noServices(t.pc) || !freshTarget(t.root) {
		return errors.New("仅允许尚无 MRR 服务且目标目录不存在的全新安装，请勿覆盖或接管原实例")
	}
	if t.chosen.Path == "" || len(t.chosen.Hash) != 64 {
		return errors.New("请先预检完整 ZIP")
	}
	if e = upgradeAllowed(t.chosen.Manifest, manifest{}); e != nil {
		return e
	}
	change, e := validateEdits(v, values{}, true)
	if e != nil {
		return e
	}
	t.log("检查新目录、JDK 21、端口、磁盘与服务归属")
	if e = inst.preflight(t.root, v[javaKey]); e != nil {
		return e
	}
	parent := filepath.Dir(t.root)
	if t.pc.disk(parent) < uint64(t.chosen.Size)+setupReserve {
		return errors.New("可用空间不足，需容纳解包、单文件管理器和至少 768 MiB 余量")
	}
	ports, e := installPorts(v)
	if e != nil {
		return e
	}
	if e = ports.requireFree(t.pc); e != nil {
		return e
	}
	tmp := filepath.Join(parent, ".mrr-install-"+randomText(10))
	if newPrivateDir(tmp) != nil {
		return errors.New("无法在目标磁盘创建受限暂存目录")
	}
	defer os.RemoveAll(tmp)
	stage := filepath.Join(tmp, "package")
	if e = t.verifyInstallPackage(tmp); e != nil {
		return e
	}
	var finishDB func() error
	if v[managedDB] == "yes" {
		pc, ok := t.pc.(interface {
			provision16(task, values) (func() error, error)
		})
		if !ok {
			return pgRefused
		}
		t.log("仅新服务器 · 检查服务与目录，核实离线 PostgreSQL 16")
		finishDB, e = pc.provision16(t, v)
		if e != nil {
			return e
		}
	}
	t.log("使用包内 JDBC 驱动核验 PostgreSQL 16、空库和 app 架构权限")
	if e = inst.database(v[javaKey], stage, tmp, v); e != nil {
		return e
	}
	t.log("生成受保护的密钥、配置、初始管理员口令与 WinSW 服务定义")
	prepared := filepath.Join(tmp, "prepared")
	if e = prepareInstance(prepared, t.root, stage, v[javaKey], change, ports); e != nil {
		return e
	}
	a, e := beginEvent(prepared, firstInstall, "", keysOf(change))
	if e != nil {
		return e
	}
	if e = a.step(setupSteps[0]); e != nil {
		return e
	}
	if e = markSetup(prepared, setupSteps[0]); e != nil {
		return e
	}
	// Do not trust the status shown before extraction and database checks.
	if e = ports.requireFree(t.pc); e != nil {
		return e
	}
	if !t.pc.admin() || !noServices(t.pc) || !freshTarget(t.root) || os.Rename(prepared, t.root) != nil {
		return errors.New("目标目录或服务发生变化，未注册服务")
	}
	a.dir = filepath.Join(t.root, "secrets", "manager-history")
	defer a.finish(&err)
	t.log("已创建安装目录，后续若中断请保留现场，勿重复执行首装")
	for n, id := range []string{backend, gateway} {
		if e = a.step(setupSteps[n+1]); e != nil {
			return e
		}
		if e = markSetup(t.root, setupSteps[n+1]); e != nil {
			return e
		}
		if t.pc.service(id).state != "未安装" {
			return errors.New("检测到并发服务注册，已中断")
		}
		t.log("注册并复核 " + id)
		if e = inst.register(t.root, id); e != nil {
			return e
		}
		s := t.pc.service(id)
		if s.state != stopped || !same(s.root, t.root) {
			return errors.New("新服务状态或归属未核实，未启动")
		}
	}
	if e = a.step(setupSteps[3]); e != nil {
		return e
	}
	if e = markSetup(t.root, setupSteps[3]); e != nil {
		return e
	}
	if e = inst.rotation(t.root); e != nil {
		return e
	}
	t.log("已注册入口日志轮转任务，正在执行首次部署")
	// The verified tree is already on the destination volume.
	t.chosen.Size = 0
	if e = a.step(setupSteps[4]); e != nil {
		return e
	}
	if e = markSetup(t.root, setupSteps[4]); e != nil {
		return e
	}
	if e = t.applyLocked(deploy, stage); e != nil {
		return e
	}
	if e = markSetup(t.root, setupSteps[5]); e != nil {
		return e
	}
	if finishDB != nil {
		t.log("校验已创建的 MRR 表并配置本机专用运维账号")
		if e = finishDB(); e != nil {
			return errors.New("业务安装已完成。请在配置 → 数据库管理中核对本机授权，勿再次安装。" + e.Error())
		}
	}
	return nil
}

const managerCopyLimit = 512 << 20

func copyNew(src, dst string) error {
	return copyLimited(src, dst, 256<<20)
}
func copyLimited(src, dst string, limit int64) error {
	bad := errors.New("无法复制初始化所需的运行时或运维文件")
	fi, e := os.Lstat(src)
	if e != nil || !fi.Mode().IsRegular() || fi.Size() > limit {
		return bad
	}
	in, e := os.Open(src)
	if e != nil {
		return bad
	}
	defer in.Close()
	out, e := os.OpenFile(dst, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if e != nil {
		return bad
	}
	n, e := io.Copy(out, io.LimitReader(in, fi.Size()+1))
	if out.Close() != nil || e != nil || n != fi.Size() {
		return bad
	}
	return nil
}

var fallbackFiles = []string{"mrrctl.ps1", "nginxctl.ps1", "rotate-nginx-logs.ps1", "nginx-control.cmd", "mrr-manager.ps1", "MRR-Manager.cmd"}

func prepareInstance(dir, root, stage, java string, change edits, ports portPlan) error {
	for i, s := range ports {
		if !validPort(s) || slices.Contains(ports[:i], s) {
			return errors.New("无效的首装端口")
		}
	}
	if newPrivateDir(dir) != nil {
		return errors.New("无法创建受限安装目录")
	}
	for _, name := range []string{"config/nginx", "secrets", "releases", "staging", "packages", "current", "logs/backend", "logs/nginx", "logs/service", "monitoring-data", "data/exports", "ops/services", "runtime", "shared", "state", "backups"} {
		if os.MkdirAll(filepath.Join(dir, name), 0700) != nil {
			return errors.New("无法创建安装子目录")
		}
	}
	if os.CopyFS(filepath.Join(dir, "runtime/nginx"), os.DirFS(filepath.Join(stage, "runtime/nginx"))) != nil {
		return errors.New("复制 Nginx 运行时失败")
	}
	// ZIPs can omit empty directories, which Nginx expects under its prefix.
	for _, sub := range []string{"logs", "temp"} {
		if os.MkdirAll(filepath.Join(dir, "runtime/nginx", sub), 0700) != nil {
			return errors.New("无法创建 Nginx 运行目录")
		}
	}
	source := filepath.Join(stage, "deploy/windows")
	for _, name := range append(append([]string{}, fallbackFiles...), "MRR-管理中心.cmd") {
		from := name
		if name == "MRR-管理中心.cmd" {
			from = "MRR-Manager.cmd"
		}
		if e := ports.copyTool(filepath.Join(source, from), filepath.Join(dir, "ops", name)); e != nil {
			return e
		}
	}
	exe, e := os.Executable()
	if e != nil || copyLimited(exe, filepath.Join(dir, "ops", "MRR-Manager.exe"), managerCopyLimit) != nil {
		return errors.New("无法保存本机管理器副本")
	}
	uri := filepath.ToSlash(root)
	nginx := filepath.Join(root, "runtime", "nginx")
	replace := strings.NewReplacer("{{MRR_ROOT}}", root, "{{MRR_URI_ROOT}}", uri, "{{JAVA_EXE}}", filepath.Join(java, "bin", "java.exe"), "{{NGINX_EXE}}", filepath.Join(nginx, "nginx.exe"), "{{NGINX_HOME}}", nginx, "{{NGINX_CONFIG}}", filepath.Join(root, nginxFile))
	for _, id := range []string{"mrr-backend", "mrr-gateway"} {
		if e := copyNew(filepath.Join(stage, "runtime/winsw/WinSW-x64.exe"), filepath.Join(dir, "ops/services", id+".exe")); e != nil {
			return e
		}
	}
	for k, n := range map[string]int{"JWT_SECRET_KEY": 48, "aes.secret.key": 24, "mrr.oss.vault.key": 32, "mrr.integration.clients[0].secret": 48} {
		change.secret[k] = randomText(n)
	}
	const initial = "secrets/initial-admin-password.txt"
	change.secret["mrr.bootstrap.admin-secret-file"] = uri + "/" + initial
	change.prod["archive.export.temp-directory"] = "${ARCHIVE_EXPORT_TEMP_DIRECTORY:" + uri + "/data/exports}"
	for dest, value := range map[string]string{initial: randomText(24) + "\r\n", maintenanceFile: "# maintenance disabled\r\n", "shared/healthz.txt": "ok\r\n"} {
		if e := writeNew(filepath.Join(dir, dest), value); e != nil {
			return e
		}
	}
	for dest, name := range map[string]string{
		prodFile: "templates/application-prod.template.properties", secretFile: "templates/application-secrets.properties",
		nginxFile: "templates/nginx.conf", "config/nginx/frontend-mode.inc": "templates/frontend-mode-embedded.inc",
		"config/nginx/proxy.inc": "templates/proxy.inc", "config/nginx/security-headers.inc": "templates/security-headers.inc",
		"shared/maintenance.html":      "templates/maintenance.html",
		"ops/services/mrr-backend.xml": "services/mrr-backend.xml", "ops/services/mrr-gateway.xml": "services/mrr-gateway.xml",
	} {
		body, e := smallFile(filepath.Join(source, name))
		if e != nil || body == "" {
			return fmt.Errorf("缺少安装模板 %s", name)
		}
		body = replace.Replace(body)
		if strings.Contains(body, "{{") {
			return fmt.Errorf("无法识别安装模板 %s", name)
		}
		switch dest {
		case prodFile:
			body, e = ports.renderProduction(body, change.prod)
		case nginxFile:
			body, e = ports.renderGateway(body)
		case secretFile:
			body, e = rewrite(body, change.secret)
		}
		if e != nil || strings.Contains(body, "CHANGE_ME") {
			return fmt.Errorf("安装模板含占位或配置无效 %s", name)
		}
		if strings.HasSuffix(dest, ".xml") {
			var svc struct {
				ID         string `xml:"id"`
				Executable string `xml:"executable"`
			}
			if xml.Unmarshal([]byte(body), &svc) != nil || !strings.EqualFold(svc.ID+".xml", filepath.Base(dest)) || svc.Executable == "" {
				return errors.New("WinSW 服务定义未通过检查")
			}
		}
		if e = writeNew(filepath.Join(dir, dest), body); e != nil {
			return e
		}
	}
	c := readConfig(dir)
	nginxBody, nginxErr := smallFile(filepath.Join(dir, nginxFile))
	if !c.ready() || c.app != ports[1] || c.management != ports[2] || c.web != ports[0] || c.frontend != "JAR 内嵌" || nginxErr != nil || strings.Count(nginxBody, "server 127.0.0.1:"+ports[1]+";") != 1 || readProps(filepath.Join(dir, prodFile)).values[frontHealthKey] != ports.url()+"healthz.txt" {
		return errors.New("安装模板不符合所选端口、内嵌前端或配置规范")
	}
	return nil
}

func (t task) verifyInstallPackage(tmp string) error {
	stage := filepath.Join(tmp, "package")
	if newPrivateDir(stage) != nil {
		return errors.New("无法建立包校验目录")
	}
	checked, e := extractPackage(t.chosen.Path, stage, t.chosen.Hash, t.log)
	if e != nil {
		return e
	}
	if !sameCandidate(t.chosen, checked) {
		return errors.New("发布包已变化")
	}
	if e = verifyRuntime(stage); e != nil {
		return e
	}
	return nil
}
