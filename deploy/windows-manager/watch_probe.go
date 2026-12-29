package main

import (
	"crypto/sha256"
	"fmt"
	"net"
	"net/url"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

var watchedNodes = []string{"ba01", "ba02", "ba03"}

const exportDirKey = "archive.export.temp-directory"

func watchTargets(p configPair, rules WatchRules) (map[string]string, string) {
	values, hidden := parseProps(p.prod).values, parseProps(p.secret).values
	out := map[string]string{}
	var lines []string
	for _, id := range append([]string{"db"}, watchedNodes...) {
		key, kind := "image.server-url-"+id, "http"
		if id == "db" {
			if !rules.Database {
				continue
			}
			key, kind = jdbcKey, "jdbc"
		} else if !rules.Images {
			continue
		}
		v := values[key]
		if _, ok := hidden[key]; ok {
			continue
		}
		if _, e := (field{key: key, kind: kind}).check(v); e != nil {
			continue
		}
		if id != "db" {
			u, e := url.Parse(v)
			if e != nil || u.Hostname() == "" {
				continue
			}
			port := u.Port()
			if port == "" {
				port = map[string]string{"http": "80", "https": "443"}[u.Scheme]
			}
			lines = append(lines, strings.ToUpper(id)+"    "+net.JoinHostPort(u.Hostname(), port))
		} else {
			lines = append(lines, "只读数据库    "+strings.TrimPrefix(v, "jdbc:postgresql://"))
		}
		out[id] = fmt.Sprintf("%x", sha256.Sum256([]byte(key+"\x00"+v)))
	}
	return out, strings.Join(lines, "\n")
}

func (d *watchState) authorize(p configPair, id string) bool {
	now, _ := watchTargets(p, d.Rules)
	if d.Grants[id] != "" && now[id] == d.Grants[id] {
		return true
	}
	delete(d.Grants, id)
	return false
}

func imageProbe(addr string) (string, string) {
	u, e := url.Parse(addr)
	if e != nil || u.Hostname() == "" {
		return "待核实", "地址格式异常"
	}
	port := u.Port()
	if port == "" {
		port = map[string]string{"http": "80", "https": "443"}[u.Scheme]
	}
	start := time.Now()
	c, e := net.DialTimeout("tcp", net.JoinHostPort(u.Hostname(), port), 3*time.Second)
	if e != nil {
		if n, ok := e.(net.Error); ok && n.Timeout() {
			return "异常", "连接超时 · 3 秒"
		}
		return "异常", "无法建立 TCP 连接"
	}
	_ = c.Close()
	return "通过", fmt.Sprintf("连接可达 · %d ms", time.Since(start).Milliseconds())
}
func (d *watchState) dependencies(t task, allow bool) {
	p, e := readPair(t.root)
	v := parseProps(p.prod).values
	add := func(id, name, group, key, state, note string) {
		d.Probes = append(d.Probes, Probe{id, name, group, state, note, key})
	}
	permit := func(id string) bool {
		if !allow || e != nil || !d.authorize(p, id) {
			return false
		}
		fresh, err := readPair(t.root)
		return err == nil && fresh == p && d.authorize(fresh, id)
	}
	dbState, dbDetail := "未授权", "需授权已保存目标"
	ocrState, ocrDetail := "未检查", "无只读队列证据"
	if permit("db") {
		db, err := t.databaseTarget(p, "mrr_ops_read")
		dbState, dbDetail = "待核实", "请核实专用只读角色和精确授权"
		if err == nil && exactPass(db) {
			dbState, dbDetail = "异常", "主库、版本或关键表未通过"
			if result, err := t.pg.query(db, configuredProbeSQL); err == nil && result == "ok" {
				dbState, dbDetail = "通过", "已保存主库 · 版本与表通过"
				if pendingState(t.root) == "" && permit("db") && exactPass(db) {
					if raw, err := t.pg.query(db, workSQL()); err == nil {
						sample := parseWorkload(raw, time.Now())
						if len(sample.Items) > 1 {
							r := sample.Items[1]
							ocrState, ocrDetail = "通过", fmt.Sprintf("队列可查 · 活动 %d，暂停 %d", r.InFlight, r.Queued)
							if r.Queued > 0 {
								ocrState = "待核实"
							}
						}
					}
				}
			}
		}
	}
	add("db", "PostgreSQL 16", "基础服务", jdbcKey, dbState, dbDetail)
	for i, id := range watchedNodes {
		key := "image.server-url-" + id
		status, note := "未授权", "目标缺失或需重新授权"
		if permit(id) {
			status, note = imageProbe(v[key])
		}
		add(id, fmt.Sprintf("影像节点 %02d", i+1), "影像调阅", key, status, note)
	}
	add("ocr", "OCR 任务", "识别与导出", "ocr.runtime.max-workers", ocrState, ocrDetail)
	path := v[exportDirKey]
	state, note := "未检查", "未声明本机暂存路径"
	if path != "" && isWatchLocal(path) {
		if normalTree(path) {
			state, note = "通过", "仅确认本机目录存在"
		} else {
			state, note = "异常", "暂存目录缺失或不可核实"
		}
	}
	add("export", "导出暂存", "识别与导出", exportDirKey, state, note)
}
func (d *watchState) collect(t task, scheduled bool, now time.Time) {
	s := inspect(t.pc, t.root)
	stamp := now.Format(time.DateTime)
	if scheduled {
		if d.expired(now) {
			d.clock(now)
		}
		d.Heart = stamp
	}
	d.Last = stamp
	d.Probes = nil
	for i, x := range []service{s.gate, s.back} {
		p := Probe{ID: []string{"entry", "backend"}[i], Name: []string{"入口网关", "MRR 后端"}[i], Group: "基础服务", State: "异常", Note: "服务停止或归属未核实"}
		if x.state == running && same(x.root, t.root) {
			if i == 0 {
				p.Note = s.entry
				if s.entry == "首页及探针可达" && s.config.maintenance == "关闭" || s.entry == "维护响应 503" && s.config.maintenance == "开启" {
					p.State = "通过"
				}
			} else {
				p.Note = "健康或版本不符"
				if s.health == "UP" && s.identity == "一致" {
					p.State = "通过"
					p.Note = "健康与版本一致"
				}
			}
		}
		d.Probes = append(d.Probes, p)
	}
	d.dependencies(t, s.belongs())
	d.storage(t.root, now)
	seen := map[string]bool{}
	for _, p := range d.Probes {
		seen[p.ID] = true
		d.observe(p, now)
	}
	for i := range d.Alarms {
		a := &d.Alarms[i]
		if a.Code != "monitor" && a.Closed == "" && !seen[a.Code] {
			a.Verified = ""
		}
	}
	if scheduled {
		d.clock(now)
	}
}
func backupProof(root string, t time.Time) BackupProof {
	var b BackupProof
	dir, e := archiveDir(root, false)
	if e != nil {
		b.Unverified++
		return b
	}
	if dir == "" {
		return b
	}
	ids, e := recordIDs(dir, archivePrefix, ".json")
	if e != nil {
		b.Unverified++
		return b
	}
	latest, trial := "", ""
	for _, id := range ids {
		a, e := readArchive(dir, id)
		if e != nil || a.Problem != "" || a.Checked > t.Format(time.DateTime) || a.Time > t.Format(time.DateTime) {
			b.Unverified++
			continue
		}
		if a.External {
			b.External++
			continue
		}
		fi, e := archiveInfo(a.file(dir))
		if e != nil || fi.Size() != a.Size {
			b.Unverified++
			continue
		}
		if a.Time > b.Generated {
			b.Generated = a.Time
			latest = a.ID
		}
		if a.Checked > b.Checked {
			b.Checked = a.Checked
		}
		if a.DrillState == "" && a.Drill > b.Drill && a.Drill <= t.Format(time.DateTime) {
			b.Drill = a.Drill
			trial = a.ID
		}
	}
	b.Same = latest != "" && latest == trial
	return b
}
func (d *watchState) storage(root string, now time.Time) {
	d.Proof = backupProof(root, now)
	prev := d.Disks
	d.Disks = nil
	p, _ := readPair(root)
	cfg := parseProps(p.prod).values
	for _, location := range [][2]string{{root, "安装与日志"}, {filepath.Join(root, "secrets"), "数据库备份"}, {cfg[exportDirKey], "导出暂存"}} {
		if !isWatchLocal(location[0]) || !normalTree(location[0]) {
			continue
		}
		id, total, free := volumeInfo(location[0])
		if id == "" || total == 0 {
			continue
		}
		found := false
		for i, v := range d.Disks {
			if v.ID == id {
				d.Disks[i].Name += "、" + location[1]
				found = true
			}
		}
		if found {
			continue
		}
		disk := WatchDisk{ID: id, Name: location[1], Total: float64(total) / (1 << 30), Free: float64(free) / (1 << 30)}
		day := now.Format(time.DateOnly)
		for _, old := range prev {
			if old.ID == id {
				for _, pt := range old.Points {
					if pt.Day >= now.AddDate(0, 0, -6).Format(time.DateOnly) && pt.Day < day {
						disk.Points = append(disk.Points, pt)
					}
				}
			}
		}
		disk.Points = append(disk.Points, DiskPoint{day, disk.Free})
		d.Disks = append(d.Disks, disk)
	}
	for _, v := range d.Disks {
		p := Probe{ID: "disk-" + v.ID, Group: "容量保障", Name: v.ID + " 盘可用空间", Note: fmt.Sprintf("剩余 %.1f%%", v.Free*100/v.Total), State: "未设规则"}
		if d.Rules.Limits {
			p.State = "通过"
			if v.Free/v.Total < 0.15 {
				p.State = "异常"
			}
		}
		d.Probes = append(d.Probes, p)
	}
	for _, k := range []struct {
		id, name, stamp string
		limit           int
	}{{"backup", "备份时效", d.Proof.Generated, d.Rules.backupHours()}, {"drill", "隔离演练", d.Proof.Drill, 720}} {
		p := Probe{ID: k.id, Group: "容量保障", Name: k.name, State: "未设规则", Note: or(k.stamp, "缺少可信记录")}
		if d.Rules.Limits {
			p.State = "通过"
			if k.stamp == "" {
				p.State = "异常"
				p.Note = "缺少可信记录，需人工核查"
			} else if elapsed(now, k.stamp) > time.Duration(k.limit)*time.Hour {
				p.State = "异常"
				p.Note = "已超过 " + strconv.Itoa(k.limit) + " 小时"
			}
		}
		d.Probes = append(d.Probes, p)
	}
}
