package main

import (
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

type ScanRequest struct {
	Ports     map[string]string `json:"ports"`
	Root      string            `json:"root"`
	Java      string            `json:"java"`
	Scenario  string            `json:"scenario"`
	Installed bool              `json:"installed"`
	Running   bool              `json:"running"`
	Paused    bool              `json:"paused"`
	Package   bool              `json:"package"`
	DBChecked bool              `json:"dbChecked"`
}

type Finding struct {
	Code   string `json:"code"`
	Name   string `json:"name"`
	Level  string `json:"level"`
	Detail string `json:"detail"`
	Advice string `json:"advice"`
	Page   string `json:"page"`
}
type Scan struct {
	ID    string    `json:"id"`
	Time  string    `json:"time"`
	Fresh bool      `json:"fresh"`
	Demo  bool      `json:"demo"`
	Items []Finding `json:"items"`
	Text  string    `json:"text"`
}

type localFacts struct {
	ports                         portPlan
	path, volume, java, available bool
	task                          string
	idle                          [3]bool
}

const setupReserve = (768 << 20) + managerCopyLimit

// Values in findings are selected from fixed messages. Never pass a path,
// raw property, hostname, error, log line or other input to the report.
func (r *Scan) add(code, name, level, detail, advice, page string) {
	r.Items = append(r.Items, Finding{code, name, level, detail, advice, page})
}
func (r *Scan) check(code, name string, passed bool, good, bad, fix, page string) {
	if passed {
		r.add(code, name, "ok", good, "", "")
		return
	}
	r.add(code, name, "fail", bad, fix, page)
}
func (r *Scan) capacity(bytes, need uint64, exact bool) {
	switch {
	case bytes == 0:
		r.add("ENV-04", "磁盘空间", "warn", "无法读取可用空间", "核对本机目录、磁盘状态与访问权限。", "")
	case bytes < need:
		r.add("ENV-04", "磁盘空间", "fail", fmt.Sprintf("距预留要求还差 %d MiB", (need-bytes+(1<<20)-1)>>20), "释放安装盘空间或更换目标磁盘，再执行检查。", "")
	case !exact:
		r.add("ENV-04", "磁盘空间", "warn", "基础余量足够，尚未计入离线包", "选择完整 ZIP 后重新检查实际容量。", "deploy")
	default:
		r.add("ENV-04", "磁盘空间", "ok", "满足当前检查的容量要求", "", "")
	}
}
func (r *Scan) installChecks(f localFacts, free uint64, chosen candidate, packageOK bool, db Finding) {
	r.add("SVC-01", "服务注册", "ok", "未发现已有 MRR 服务", "", "")
	r.check("ENV-02", "安装目录", f.path && f.available, "目录可用于首装", "目录已存在、格式不符或父目录不可用", "载入本机新目录，保留已有实例和密钥。父目录须已存在，末级目录须未创建。", "")
	r.check("ENV-03", "磁盘类型", f.volume, "本机固定 NTFS 磁盘", "未核实为本机固定 NTFS 磁盘", "选择本机固定 NTFS 磁盘并重新载入目录。", "")
	selected := chosen.Hash != ""
	need := uint64(setupReserve)
	if selected && packageOK {
		need += uint64(chosen.Size)
	}
	r.capacity(free, need, selected && packageOK)
	r.check("ENV-05", "JDK 21", f.java, "JDK 目录和编译工具已核实", "未找到可用的 JDK 21", "填写 JDK 21 根目录，检查 release 文件和 Java 编译工具后重新检查。", "")
	switch f.task {
	case "conflict":
		r.add("ENV-06", "日志轮转任务", "fail", "发现已有同名任务", "先确认是否有旧实例或未完成的首装，不要直接删除任务。", "")
	case "clear":
		r.add("ENV-06", "日志轮转任务", "ok", "未发现同名任务文件", "", "")
	default:
		r.add("ENV-06", "日志轮转任务", "warn", "任务状态未核实", "请管理员核对任务计划程序中的 MRR 日志轮转任务。", "")
	}
	if f.ports == (portPlan{}) {
		f.ports = setupPorts
	}
	for i, p := range f.ports {
		r.check("NET-0"+fmt.Sprint(i+1), []string{"入口端口", "业务端口", "管理端口"}[i]+" "+p, f.idle[i], "可用", "端口被占用或不可绑定", "在安装与部署中调整该端口，检查后重试。不要结束其他程序。", "deploy")
	}
	switch {
	case !selected:
		r.add("PKG-01", "离线包", "skip", "尚未选择完整 ZIP", "先校验离线包，再复查磁盘容量。", "deploy")
	case !packageOK:
		r.add("PKG-01", "离线包", "fail", "文件缺失或与已校验内容不符", "重新选择可信完整包，独立核对发布摘要。", "deploy")
	default:
		r.add("PKG-01", "离线包", "ok", "本次所选包已通过检查", "", "")
	}
	if db.Code == "" || !selected || !packageOK {
		r.add("DB-01", "数据库验证", "skip", "本机检查未连接数据库", "在首装表单单独验证数据库，安装时还会复查。", "deploy")
	} else {
		r.Items = append(r.Items, db)
	}
}
func (r *Scan) runtimeChecks(s snapshot) {
	r.check("SVC-01", "服务归属", s.belongs(), "两项服务均指向当前目录", "注册缺失、权限不足或目录不匹配", "核对两项服务的注册位置、账户权限和当前目录，避免重复安装。", "")
	for i, svc := range []service{s.gate, s.back} {
		code, name := []string{"SVC-02", "SVC-03"}[i], []string{"入口网关", "MRR 后端"}[i]
		switch svc.state {
		case running:
			r.add(code, name, "ok", "正在运行", "", "")
		case stopped:
			if s.stopped() {
				r.add(code, name, "skip", "服务已停止", "如需提供服务，请确认维护安排后启动。", "home")
			} else {
				r.add(code, name, "fail", "只有一项服务已停止", "请核对两个服务的启动顺序、配置和最近一次操作。", "logs")
			}
		case "未安装":
			r.add(code, name, "fail", "未找到服务注册", "检查上次安装是否中断，保留目录与密钥。", "logs")
		default:
			r.add(code, name, "warn", "状态暂时无法确认", "确认查询权限，等待服务切换完成后复查。", "")
		}
	}
	r.check("CFG-01", "配置完整性", s.config.ready(), "关键配置检查通过", "部分关键配置无法确认", "打开配置管理，核实占位值、缺失项、端口和文件权限。", "config")
	r.check("VER-01", "发布清单", s.linkError == "" && s.current.Version != "", "当前版本清单可读", "版本目录或清单待核实", "核对发布目录和版本联接。新实例请确认是否已经首次部署。", "deploy")
	if s.back.state != running || !same(s.root, s.back.root) {
		r.add("APP-01", "后端健康", "skip", "后端未运行或归属未确认", "", "")
		r.add("VER-02", "运行版本", "skip", "无法比对运行身份", "", "")
	} else {
		r.check("APP-01", "后端健康", s.health == "UP", "健康探针通过", "健康探针未通过", "检查后端启动进度、管理端口及数据库依赖，再复查。", "config")
		if s.current.Version == "" || s.identity == "未核实" {
			r.add("VER-02", "运行版本", "warn", "运行版本未核实", "核实管理端口、发布清单与后端启动状态。", "home")
		} else {
			r.check("VER-02", "运行版本", s.identity == "一致", "版本及提交与清单匹配", "实际进程版本与清单不一致", "检查当前发布联接与服务进程。确认唯一实例后再安排维护。", "home")
		}
	}
	switch {
	case s.gate.state != running || !same(s.root, s.gate.root):
		r.add("APP-02", "入口响应", "skip", "网关未运行或归属未确认", "", "")
	case s.config.maintenance == "开启" && s.entry == "维护响应 503":
		r.add("APP-02", "入口响应", "ok", "维护响应符合预期", "", "")
	default:
		r.check("APP-02", "入口响应", s.config.maintenance == "关闭" && s.entry == "首页及探针可达", "首页和网关探针可达", "入口响应与预期不符", "复核 Nginx 监听端口、维护开关和探针，确认安全后再恢复访问。", "home")
	}
	r.capacity(s.disk, 512<<20, true)
	r.add("DB-01", "数据库连接", "skip", "运行巡检不直连数据库", "请结合后端健康与院内数据库监控核实。", "")
}
func matchesPackage(c candidate) bool {
	st, e := os.Lstat(c.Path)
	if e != nil || !st.Mode().IsRegular() || st.Size() <= 0 || st.Size() > maxArchive {
		return false
	}
	f, e := os.Open(c.Path)
	if e != nil {
		return false
	}
	defer f.Close()
	h := sha256.New()
	n, e := io.Copy(h, io.LimitReader(f, maxArchive+1))
	return e == nil && n == st.Size() && hex.EncodeToString(h.Sum(nil)) == c.Hash
}

func (d *Desktop) Diagnose(in ScanRequest) (Scan, error) {
	if d.smoke || !d.busy.TryLock() {
		return Scan{}, errBusy
	}
	defer d.busy.Unlock()
	d.report = Scan{}
	d.reportRoot = ""
	r := Scan{ID: randomText(12), Time: time.Now().Format("2006-01-02 15:04:05"), Demo: d.live == nil}
	ports, e := installPorts(in.Ports)
	if e != nil {
		return Scan{}, e
	}
	if d.live == nil {
		if d.simulate == nil {
			return Scan{}, errors.New("检查组件不可用")
		}
		d.simulate(&r, in)
	} else {
		t := d.live.job
		if !same(t.root, in.Root) {
			return Scan{}, errors.New("安装目录已变化，请重新载入后再检查")
		}
		s := inspect(t.pc, t.root)
		r.Fresh = s.back.state == "未安装" && s.gate.state == "未安装"
		r.permission(t.pc.admin())
		if r.Fresh {
			f := d.localChecks(t.root, in.Java)
			f.available = freshTarget(t.root)
			f.ports = ports
			for i, port := range ports {
				f.idle[i] = t.pc.testPort(port, i == 0) == portFree
			}
			r.installChecks(f, t.pc.disk(filepath.Dir(t.root)), t.chosen, matchesPackage(t.chosen), d.live.dbResult)
		} else {
			r.runtimeChecks(s)
			r.checkWeb(s)
		}
	}
	r.Text = r.render()
	d.report = r
	return r, nil
}

func (r *Scan) permission(admin bool) {
	if admin {
		r.add("ENV-01", "运行权限", "ok", "已获得管理员权限", "", "")
		return
	}
	r.add("ENV-01", "运行权限", "warn", "当前仅可查看", "需要完整检查或执行变更时，请以管理员身份打开。", "")
}

func (r Scan) render() string {
	var b strings.Builder
	head := "Windows 本机"
	if r.Demo {
		head = "Mac 演练 · 仅供示例"
	}
	kind := "运行巡检"
	if r.Fresh {
		kind = "首装预检"
	}
	fmt.Fprintf(&b, "MRR 脱敏检查报告  ·  %s\r\n%s  ·  管理器 %s\r\n检查时间  %s\r\n\r\n", kind, head, version, r.Time)
	labels := map[string]string{"ok": "通过", "warn": "需确认", "fail": "异常", "skip": "未检查"}
	for _, item := range r.Items {
		name := item.Name
		for i, code := range []string{"NET-01", "NET-02", "NET-03"} {
			if item.Code == code {
				name = portNames[i]
			}
		}
		fmt.Fprintf(&b, "[%s] %s  %s  ·  %s\r\n", labels[item.Level], item.Code, name, item.Detail)
		if item.Advice != "" {
			fmt.Fprintf(&b, "  建议  %s\r\n", item.Advice)
		}
	}
	b.WriteString("\r\n此记录仅反映检查时的状态，不代替现场验收。\r\n")
	return b.String()
}
