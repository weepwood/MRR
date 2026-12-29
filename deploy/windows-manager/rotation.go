package main

import (
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"strings"
	"time"
)

const maxKeep = 52

type backupRule struct {
	Clock   string `json:"clock"`
	Weekday int    `json:"weekday"` // ISO Monday=1 ... Sunday=7. Zero preserves legacy daily schedules.
	Keep    int    `json:"keep"`    // Zero never authorizes removal.
}

func (p planState) rule() backupRule { return backupRule{p.Clock, p.Weekday, p.Keep} }
func (r backupRule) valid() bool {
	return planClock(r.Clock) && r.Weekday >= 0 && r.Weekday <= 7 && r.Keep >= 0 && r.Keep <= maxKeep
}
func parseBackupRule(input string) (backupRule, error) {
	var r backupRule
	err := json.Unmarshal([]byte(input), &r)
	canonical, _ := json.Marshal(r)
	if err != nil || !r.valid() || string(canonical) != input {
		return backupRule{}, errors.New("请检查备份时间、星期和保留份数（1 至 52 份）")
	}
	return r, nil
}
func (r backupRule) matches(t time.Time) bool {
	return r.Weekday == 0 || r.Weekday%7 == int(t.Weekday())
}
func (r backupRule) next(now time.Time) time.Time {
	at := nextDaily(now, r.Clock)
	for i := 0; i < 7 && !r.matches(at); i++ {
		at = at.AddDate(0, 0, 1)
	}
	return at
}
func (r backupRule) previous(now time.Time) time.Time {
	days := 1
	if r.Weekday != 0 {
		days = 7
	}
	return r.next(now).AddDate(0, 0, -days)
}
func (r backupRule) label() string {
	return [...]string{"每天", "每周一", "每周二", "每周三", "每周四", "每周五", "每周六", "每周日"}[r.Weekday] + " " + r.Clock + " "
}
func (r backupRule) retention() string {
	if r.Keep == 0 {
		return "不自动删除"
	}
	return fmt.Sprintf("滚动保留最近 %d 份", r.Keep)
}
func (r backupRule) consent() string {
	out := "\n" + r.retention() + "。"
	if r.Weekday != 0 {
		out += "\n若仅每周备份，故障时可能丢失接近一周的新增数据。"
	}
	if r.Keep > 0 {
		out += "\n新归档校验通过后，将永久删除同一实例、同一数据库目标超过份数的旧滚动备份（含此前启用轮换的备份）。不清理手动、外部、旧版和未启用轮换的备份。请确认符合保留制度且已有异机副本。"
	}
	return out
}
func (r WatchRules) backupHours() int {
	if r.Weekly {
		return 7*24 + 2
	}
	return 24
}

type backupCapacity struct {
	Free     uint64 `json:"free"`
	Size     int64  `json:"size"`
	Database uint64 `json:"database"`
}

// Local metadata only. No database connection is made to estimate capacity.
func (t task) backupSpace() *backupCapacity {
	c := &backupCapacity{Free: t.pc.disk(t.root)}
	d, err := archiveDir(t.root, false)
	if err != nil || d == "" {
		return c
	}
	c.Free = t.pc.disk(d)
	ids, err := recordIDs(d, archivePrefix, ".json")
	if err != nil {
		return c
	}
	for _, id := range ids {
		a, e := readArchive(d, id)
		if e != nil || a.External || a.Problem != "" || a.OriginalSize == 0 {
			continue
		}
		if fi, e := archiveInfo(a.file(d)); e == nil && fi.Size() == a.Size {
			c.Size = a.Size
			c.Database = a.OriginalSize
			break
		}
	}
	return c
}

// A provenance check for accidental mixups. The restricted ACL, not the
// checksum, is the security boundary. Old archives never acquire a tag.
func (p planState) origin(a Archive) string {
	return fmt.Sprintf("%x", sha256.Sum256([]byte(fmt.Sprintf("mrr-schedule-v1\x00%s\x00%s\x00%s\x00%s\x00%d\x00%t",
		strings.ToLower(filepath.Clean(p.Root)), p.Grant, a.ID, a.Hash, a.Size, a.Rolling))))
}

var rotationErr = errors.New("滚动备份文件、记录或权限无法核实")

func matchesDump(f *os.File, a Archive) bool {
	h := sha256.New()
	n, e := io.Copy(h, f)
	return e == nil && n == a.Size && fmt.Sprintf("%x", h.Sum(nil)) == a.Hash
}
func recordPath(d, id string) string  { return filepath.Join(d, archivePrefix+id+".json") }
func retiredPath(d, id string) string { return filepath.Join(d, "retired-"+id+".json") }

// Called only after the new archive and its record were published, while
// the instance lock is held. Build and validate the complete set first.
func (p planState) rotate(dir string, newest Archive) (int, error) {
	if p.Keep == 0 {
		return 0, nil
	}
	actual, e := archiveDir(p.Root, false)
	if e != nil || actual == "" || actual != dir || !p.Enabled || p.Revoked || p.Mode != dailyMode || !p.rule().valid() || !validHash(p.Grant) || recordTime(newest.ID) == "" || !newest.Rolling || !newest.Automatic || newest.External || newest.Origin != p.origin(newest) {
		return 0, rotationErr
	}
	ids, e := recordIDs(dir, archivePrefix, ".json")
	if e != nil {
		return 0, rotationErr
	}
	var group []Archive
	for _, id := range ids {
		a, e := readArchive(dir, id)
		if e != nil {
			return 0, rotationErr
		}
		if !a.Automatic || !a.Rolling || a.External || a.Origin != p.origin(a) {
			continue
		}
		if a.Problem != "" || a.DrillState != "" || a.OriginalSize == 0 || !privatePath(recordPath(dir, id), false) {
			return 0, rotationErr
		}
		fi, e := archiveInfo(a.file(dir))
		if e != nil || fi.Size() != a.Size {
			return 0, rotationErr
		}
		if id == newest.ID {
			if a.Hash != newest.Hash || a.Size != newest.Size {
				return 0, rotationErr
			}
		} else if id[:16] >= newest.ID[:16] {
			return 0, rotationErr
		}
		group = append(group, a)
	}
	if len(group) == 0 || group[0].ID != newest.ID {
		return 0, rotationErr
	}
	if len(group) <= p.Keep {
		return 0, nil
	}
	// Validate surviving backups as well as the deletion candidates. A
	// damaged copy must not displace a usable recovery point.
	for i, a := range group {
		if i >= p.Keep {
			if _, e = os.Lstat(retiredPath(dir, a.ID)); !os.IsNotExist(e) {
				return 0, rotationErr
			}
		}
		h, n, e := hashArchive(a.file(dir))
		if e != nil || h != a.Hash || n != a.Size {
			return 0, rotationErr
		}
	}
	removed := 0
	for i := len(group) - 1; i >= p.Keep; i-- {
		a := group[i]
		if current, e := readArchive(dir, a.ID); e != nil || current != a || !privatePath(recordPath(dir, a.ID), false) {
			return removed, rotationErr
		}
		// Keep the original metadata under a non-active prefix for audit.
		// A crash before rename leaves a visible missing-file warning.
		if e = removeVerifiedDump(a.file(dir), a); e != nil {
			return removed, rotationErr
		}
		removed++
		if e = os.Rename(recordPath(dir, a.ID), retiredPath(dir, a.ID)); e != nil {
			return removed, rotationErr
		}
	}
	return removed, nil
}
