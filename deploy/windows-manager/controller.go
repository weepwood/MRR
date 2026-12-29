package main

import (
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"
)

// Desktop only receives trusted OS callbacks at startup. No client-supplied
// mode, filesystem command, executable or output path is accepted.
type Desktop struct {
	draft       atomic.Bool
	live        *Live
	report      Scan
	reportRoot  string
	saveAs      func(string) (string, error)
	localChecks func(string, string) localFacts
	simulate    func(*Scan, ScanRequest)
	validOutput func(string) bool
	busy        sync.Mutex
	smoke       bool
	java        string
	choose      func() (string, error)
	progress    emit
	ready       func()
}

func (d *Desktop) Ready() {
	if d.smoke && d.ready != nil {
		d.ready()
	}
}
func (d *Desktop) PickZIP() Result {
	if d.smoke || !d.busy.TryLock() {
		return Result{Error: "当前操作未结束"}
	}
	defer d.busy.Unlock()
	file, e := d.choose()
	if e != nil {
		return Result{Error: "文件选择器不可用"}
	}
	if file == "" {
		return Result{Cancelled: true}
	}
	if d.live == nil {
		return inspectZIP(file, d.progress, nil)
	}
	d.live.dbResult = Finding{}
	d.live.job.chosen = candidate{}
	if !d.live.local(file) {
		return Result{Error: "请选择本机磁盘上的 ZIP"}
	}
	return inspectZIP(file, d.progress, &d.live.job.chosen)
}

// Only the Windows application registers this binding. All mutable state is
// protected by the same lock, including during confirmation and revalidation.
type Live struct {
	recoveryProof *restorePlan
	singleProof   localProof
	vaultProof    vaultConfig
	vaultAt       time.Time
	clientProof   clientTarget
	clientAt      time.Time
	pickArchive   func() (string, error)
	busy          *sync.Mutex
	job           task
	local         func(string) bool
	elevate       func() bool
	editing       editSession
	restore       selection
	dbResult      Finding
	token         string
}
type StatusView struct {
	PortChange    string            `json:"portChange"`
	PreviousPorts map[string]string `json:"previousPorts"`
	Sources       map[string]string `json:"sources"`
	Review        ReviewView        `json:"review"`
	Pending       string            `json:"pending"`
	Schema        int               `json:"schema"`
	Database      string            `json:"database"`
	Root          string            `json:"root"`
	Host          string            `json:"host"`
	Admin         bool              `json:"admin"`
	Fresh         bool              `json:"fresh"`
	Running       bool              `json:"running"`
	Stopped       bool              `json:"stopped"`
	Backend       string            `json:"backend"`
	Gateway       string            `json:"gateway"`
	Health        string            `json:"health"`
	Identity      string            `json:"identity"`
	Maintenance   string            `json:"maintenance"`
	Entry         string            `json:"entry"`
	Frontend      string            `json:"frontend"`
	Business      string            `json:"business"`
	Web           string            `json:"web"`
	Management    string            `json:"management"`
	Version       string            `json:"version"`
	Commit        string            `json:"commit"`
	Summary       string            `json:"summary"`
	Free          string            `json:"free"`
	Settings      map[string]string `json:"settings"`
	Issues        []string          `json:"issues"`
	Unknown       int               `json:"unknown"`
	Denied        map[string]string `json:"denied"`
}
type FormData struct {
	Base  map[string]string `json:"base"`
	Token string            `json:"token"`
}

var controls = map[string]string{"start": start, "stop": stop, "restart": restart, "pause": pause, "resume": resume, "deploy": deploy}
var errBusy = errors.New("管理器正忙，请等待当前操作完成")

func (l *Live) Status() (StatusView, error) {
	if !l.busy.TryLock() {
		return StatusView{}, errBusy
	}
	defer l.busy.Unlock()
	return l.status(), nil
}
func (l *Live) status() StatusView {
	t := l.job
	s := inspect(t.pc, t.root)
	c := s.config
	host, _ := os.Hostname()
	v := StatusView{Root: t.root, Host: or(host, "本机"), Admin: t.pc.admin(), Fresh: s.back.state == "未安装" && s.gate.state == "未安装",
		Running: s.running(), Stopped: s.stopped(), Backend: s.back.state, Gateway: s.gate.state, Health: s.health, Identity: s.identity,
		Maintenance: c.maintenance, Entry: s.entry, Frontend: c.frontend, Business: c.app, Web: c.web, Management: c.management,
		Version: s.current.Version, Commit: s.current.Commit, Summary: s.summary(), Free: "未核实", Settings: c.display,
		Issues: c.issues, Unknown: c.unknown, Denied: map[string]string{}}
	if s.current.valid() {
		v.Schema = s.current.Config.Schema
		v.Database = s.current.Database.Min + " – " + s.current.Database.Max
	}
	if t.editAllowed() {
		v.Pending = pendingState(t.root)
		v.Review = reviewStatus(t.root)
		v.Sources = sources(t.root)
		if activePortRecord(t.root) {
			v.Denied["save"] = portPending.Error()
			v.PortChange = "invalid"
			if p, e := loadPortRecord(t.root); e == nil {
				v.PortChange = p.ID
				v.PreviousPorts = p.From.fields()
			}
		}
	}
	if s.disk != 0 {
		v.Free = fmt.Sprintf("%.1f GiB", float64(s.disk)/(1<<30))
	}
	for id, action := range controls {
		if e := t.ready(s, action); e != nil {
			v.Denied[id] = e.Error()
		}
	}
	if !t.editAllowed() {
		v.Denied["save"] = "需管理员权限和两项服务的可信注册目录"
	}
	if reason := l.installBlock(v); reason != "" {
		v.Denied["install"] = reason
	}
	return v
}
func (l *Live) installBlock(v StatusView) string {
	switch {
	case !v.Admin:
		return "请以管理员身份打开"
	case !v.Fresh:
		return "已有服务或服务状态未核实"
	case !freshTarget(l.job.root):
		return "首装目录必须尚未创建，父目录必须存在"
	case l.job.chosen.Hash == "":
		return "请先选择本机完整 ZIP 并核对摘要"
	}
	return ""
}
func (l *Live) LoadRoot(path string) (StatusView, error) {
	if !l.busy.TryLock() {
		return StatusView{}, errBusy
	}
	defer l.busy.Unlock()
	path = filepath.Clean(strings.TrimSpace(path))
	if !l.local(path) || (!normalTree(path) && !freshTarget(path)) {
		return StatusView{}, errors.New("请用本地普通目录，首装只允许尚不存在的末级目录")
	}
	l.dbResult = Finding{}
	l.job.root = path
	l.job.chosen = candidate{}
	l.clearEditor()
	return l.status(), nil
}
func (l *Live) Elevate() error {
	if !l.busy.TryLock() {
		return errBusy
	}
	defer l.busy.Unlock()
	if l.job.pc.admin() || l.elevate == nil || !l.elevate() {
		return errors.New("提升权限未完成，请右键选择以管理员身份运行")
	}
	return nil
}
func (l *Live) clearEditor() { l.token = ""; l.editing = editSession{}; l.restore = selection{} }
func (l *Live) Edit() (FormData, error) {
	if !l.busy.TryLock() {
		return FormData{}, errBusy
	}
	defer l.busy.Unlock()
	l.clearEditor()
	s, e := l.job.openEditor()
	if e != nil {
		return FormData{}, e
	}
	l.editing = s
	l.token = randomText(24)
	return FormData{Base: s.visible, Token: l.token}, nil
}

// Confirmation text is assembled from the verified local state, independently
// of the Vue view. The task lock, service checks and ZIP rehash run again.
func (l *Live) Run(id, root, hash, token string, input map[string]string) (string, error) {
	if !l.busy.TryLock() {
		return "", errBusy
	}
	defer l.busy.Unlock()
	defer clear(input)
	t := l.job
	if !t.pc.admin() || !same(root, t.root) {
		return "", errors.New("目录或权限已变化，请刷新")
	}
	action := controls[id]
	if id == "save" {
		action = saveConfig
	}
	if id == "install" {
		action = firstInstall
	}
	if action == "" {
		return "", errors.New("不支持的操作")
	}
	if reason := l.status().Denied[id]; reason != "" {
		return "", errors.New(reason)
	}
	msg := action + "\n目标目录    " + t.root + "\n\n请确认已经获得授权、目录可信、有可用备份，且其他工具和计划任务不会同时操作。"
	if id == "save" || id == "install" {
		if id == "save" {
			why, e := changeReason(input)
			if e != nil {
				return "", e
			}
			t.category = why
		}
		if id == "save" && (token == "" || token != l.token) {
			return "", errors.New("编辑会话已过期，请重新打开编辑页")
		}
		delta, e := validateEdits(input, l.editing.visible, id == "install")
		if e != nil {
			return "", e
		}
		if id == "save" {
			var labels []string
			for _, f := range formFields {
				if delta.prod[f.key] != "" || delta.secret[f.key] != "" {
					labels = append(labels, strings.Split(f.title, " · ")[0])
				}
			}
			msg += "\n变更原因    " + t.category
			if days := delta.prod["app.status.retention-days"]; days != "" {
				msg += "\n缩短运行记录保留期可能清理历史，改回天数无法恢复已清理记录。"
			}
			msg += "\n\n将备份后保存 " + strings.Join(labels, "、") + "。不会自动重启。"
		} else {
			p, e := installPorts(input)
			if e != nil {
				return "", e
			}
			if e = p.requireFree(t.pc); e != nil {
				return "", e
			}
			msg += p.summary()
			if input[managedDB] == "yes" {
				msg += "\n将创建全新 PostgreSQL 16 服务、" + input[dataVolume] + ":\\MRR-Data 和本机专用账号。不会覆盖现有服务、数据或角色。"
			}
			msg += "\n\nJDK 目录    " + input[javaKey] + "\n数据库    " + input[jdbcKey] + "\n请确认专用空库、影像配置、独占及密钥策略。将注册两项服务和日志轮转任务。"
		}
	} else if id != "deploy" && len(input) > 0 {
		return "", errors.New("此操作不接受配置参数")
	}
	if id == "deploy" || id == "install" {
		if hash == "" || hash != t.chosen.Hash {
			return "", errors.New("预检信息已失效，请重新选择 ZIP")
		}
		if id == "deploy" {
			j, e := t.reviewUpgrade(input)
			if e == errReviewCancelled {
				return "cancelled", nil
			}
			if e != nil {
				return "", e
			}
			t.upgrade = j
			msg += "\n\n当前版本 v" + j.From + " → 目标版本 v" + j.Target
			if j.Manual {
				msg += "\n未取得外部摘要，已选择人工核验。"
			} else {
				msg += "\n独立 SHA-256 一致。"
			}
			msg += "\n请再次确认备份、维护窗口与迁移兼容性。成功后保持维护，验收后手动恢复访问。"
		} else {
			msg += "\n\n目标版本 v" + t.chosen.Manifest.Version + "\n请确认已从可信渠道核对摘要和迁移兼容性。"
		}
		msg += "\nSHA-256\n" + hash + "\n启动应用可能执行不可逆迁移，失败不自动回滚。"
	}
	if id == "stop" || id == "restart" || id == "deploy" {
		msg += "\n运行中将使用独立只读授权复查后台任务。检测到未完成任务时不停止服务。"
	}
	if id == "stop" {
		msg += "\n将停止后端和网关，保留 PostgreSQL。"
	}
	if id == "resume" {
		msg += "\n确认允许恢复入口访问。"
	}
	if !t.confirm(msg + "\n\n继续吗？") {
		return "cancelled", nil
	}
	defer l.clearEditor()
	var e error
	switch id {
	case "save":
		e = t.save(l.editing, input)
	case "install":
		l.dbResult = Finding{}
		l.job.chosen = candidate{}
		e = t.install(input)
		if input[managedDB] == "yes" {
			if provider, ok := t.pc.(interface{ localTools() pgTools }); ok {
				l.job.pg = provider.localTools()
			}
		}

		if errors.Is(e, errInstallPort) {
			l.job.chosen = t.chosen
		}
	default:
		if id == "deploy" {
			l.job.chosen = candidate{}
		}
		e = t.apply(action)
	}
	if e != nil {
		return "", e
	}
	if id == "install" {
		ports, _ := installPorts(input)
		return "安装完成。本机访问 " + ports.url() + " 。请从受限的 secrets 目录查看 initial-admin-password.txt，用 br_admin 登录并立即改密，验证后安全删除临时文件。", nil
	}
	if id == "save" {
		return "配置已保存，备份位于 secrets 下的 config-backup-*。请在获批窗口重启 MRR。", nil
	}
	if id == "deploy" {
		return "升级完成，已核实版本和健康，入口保持维护。请验收后手动恢复访问。", nil
	}
	return action + "完成", nil
}
func (d *Desktop) connect(pc machine, root string, local func(string) bool, confirm func(string) bool, elevate func() bool) {
	d.live = &Live{busy: &d.busy, local: local, elevate: elevate, job: task{pc: pc, root: root, log: d.progress, confirm: confirm, wait: 120 * time.Second}}
}
