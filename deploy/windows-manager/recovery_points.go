package main

import (
	"archive/tar"
	"bufio"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

var (
	errLogGap = errors.New("没有覆盖该时间的连续日志和提交记录。请选更早的时间或核实原备份组")
	errPin    = errors.New("备份正在轮换或隔离恢复尚未结束。请核对任务和受限目录，未清理原件")
	errSpace  = errors.New("恢复盘空间不足，需容纳解压后的全量、日志和预留空间。请更换空闲磁盘")
	errProof  = errors.New("恢复检查已失效或备份发生变化。请重新检查")
	errTrial  = errors.New("隔离实例未确认达到目标并只读暂停。请核对日志覆盖、运行环境与备份完整性")
)

// The receiver may keep streaming while a trial pins this entire chain.
// An interrupted operation intentionally leaves the interlock in place.
func (v vaultEngine) protectRecovery() (func(), error) {
	if !vaultDir(v.chain()) {
		return nil, vaultAccess
	}
	path := filepath.Join(v.chain(), "rotation.lock")
	f, e := newPrivateFile(path)
	if e != nil {
		return nil, errPin
	}
	if f.Close() != nil {
		return nil, errPin
	}
	return func() { _ = os.Remove(path) }, nil
}

type RecoveryWindow struct {
	ID       string `json:"id"`
	From     int64  `json:"from"`
	Until    int64  `json:"until"`
	Size     int64  `json:"size"`
	Segments uint64 `json:"segments"`
	Gap      bool   `json:"gap"`
	Legacy   bool   `json:"legacy"`
	Problem  string `json:"problem"`
}
type RecoveryCheck struct {
	Token    string `json:"token"`
	Drive    string `json:"drive"`
	Need     uint64 `json:"need"`
	Free     uint64 `json:"free"`
	Segments uint64 `json:"segments"`
}
type restorePlan struct {
	check           RecoveryCheck
	base            vaultBase
	end             uint64
	cfg             vaultConfig
	actor           string
	target, expires time.Time
	digests         []string
}

func (v vaultEngine) safeBase(b vaultBase) bool {
	return segmentOK(b.Segment) && b.Segment == v.cfg.Segment && b.Timeline == v.cfg.Timeline && b.System == v.cfg.System && b.Chain == v.cfg.ID && b.Last < (^uint64(0)/b.Segment) && b.First <= b.Last && recordTime(b.ID) != ""
}

func logSpan(b vaultBase, files map[uint64]string) (uint64, bool) {
	last := b.Last
	for files[last+1] != "" {
		last++
	}
	for n := range files {
		if n > last {
			return last, true
		}
	}
	return last, false
}

func expandSegment(v vaultEngine, src, dir string, n uint64) (string, error) {
	if _, e := archiveInfo(src); e != nil {
		return "", vaultInvalid
	}
	name := strings.TrimSuffix(filepath.Base(src), ".gz")
	t, index, ok := walNumber(name, v.cfg.Segment)
	if !ok || t != v.cfg.Timeline || n != index {
		return "", vaultInvalid
	}
	in, e := os.Open(src)
	if e != nil {
		return "", vaultInvalid
	}
	defer in.Close()
	digest := sha256.New()
	z, e := gzip.NewReader(io.TeeReader(in, digest))
	if e != nil {
		return "", vaultInvalid
	}
	defer z.Close()
	f, e := os.OpenFile(filepath.Join(dir, name), os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if e != nil {
		return "", vaultAccess
	}
	valid := v.verifySegment(io.TeeReader(z, f), n)
	if f.Close() != nil || !valid {
		return "", vaultInvalid
	}
	return fmt.Sprintf("%x", digest.Sum(nil)), nil
}

// Only transaction record timestamps are used as evidence. Never infer
// coverage from the clock, archive mtime or the number of WAL files.
var commitRecord = regexp.MustCompile(`desc: COMMIT ([0-9]{4}-[0-9]{2}-[0-9]{2} [0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,6})?)( UTC| GMT|\+00)(;|$)`)

func anchors(p pgTools, dir, name string) (time.Time, time.Time, error) {
	var first, last time.Time
	exe, e := p.tool("pg_waldump")
	if e != nil {
		return first, last, e
	}
	ctx, cancel := context.WithTimeout(context.Background(), 90*time.Second)
	defer cancel()
	cmd := p.command(ctx, exe, pgTarget{}, "-p", dir, "-r", "Transaction", name, name)
	cmd.Env = append(cmd.Env, "TZ=UTC", "PGTZ=UTC")
	pipe, e := cmd.StdoutPipe()
	if e != nil || cmd.Start() != nil {
		return first, last, vaultInvalid
	}
	scanner := bufio.NewScanner(pipe)
	scanner.Buffer(make([]byte, 65536), 4<<20)
	for scanner.Scan() {
		m := commitRecord.FindStringSubmatch(strings.TrimSpace(scanner.Text()))
		if len(m) == 0 {
			continue
		}
		at, err := time.Parse(time.DateTime, m[1])
		if err != nil {
			continue
		}
		if first.IsZero() {
			first = at
		}
		last = at
	}
	if scanner.Err() != nil {
		cancel()
	}
	if cmd.Wait() != nil || scanner.Err() != nil {
		return time.Time{}, time.Time{}, errLogGap
	}
	return first, last, nil
}

// Probe a bounded number of end segments, one at a time, to avoid expanding
// the full archive at page load. Refuse to guess when the evidence is sparse.
func (v vaultEngine) window(b vaultBase, files map[uint64]string) (RecoveryWindow, error) {
	w := RecoveryWindow{ID: b.ID, Size: b.Bytes, Legacy: b.CompletedUTC == ""}
	if !v.safeBase(b) {
		return w, vaultInvalid
	}
	end, gap := logSpan(b, files)
	w.Gap = gap
	if end <= b.Last {
		return w, errLogGap
	}
	if v.free() < reserve+b.Segment {
		return w, errSpace
	}
	scratch := filepath.Join(v.chain(), ".inspect-"+newID())
	if newPrivateDir(scratch) != nil {
		return w, vaultAccess
	}
	defer os.RemoveAll(scratch)
	inspect := func(n uint64) (time.Time, time.Time, error) {
		file := files[n]
		_, e := expandSegment(v, file, scratch, n)
		if e != nil {
			return time.Time{}, time.Time{}, e
		}
		name := strings.TrimSuffix(filepath.Base(file), ".gz")
		defer os.Remove(filepath.Join(scratch, name))
		return anchors(v.tools, scratch, name)
	}
	at, e := time.Parse(time.RFC3339Nano, b.CompletedUTC)
	if w.Legacy {
		for n := b.Last + 1; n <= end && n-b.Last <= 12; n++ {
			at, _, e = inspect(n)
			if e != nil && !errors.Is(e, errLogGap) {
				return w, e
			}
			if !at.IsZero() {
				break
			}
		}
	}
	if e != nil || at.IsZero() {
		return w, errLogGap
	}
	w.From = at.Unix() + 1
	for n := end; n > b.Last && end-n < 12; n-- {
		_, last, e := inspect(n)
		if e != nil && !errors.Is(e, errLogGap) {
			return w, e
		}
		if last.IsZero() {
			continue
		}
		w.Until = last.Unix()
		if w.Until < w.From || last.After(time.Now().Add(time.Minute)) {
			return w, errLogGap
		}
		w.Segments = n - b.Last
		return w, nil
	}
	return w, errLogGap
}

func (v vaultEngine) budget(b vaultBase, segments uint64) (uint64, error) {
	var m physicalManifest
	raw, e := readRegular(filepath.Join(v.basePath(b.ID), vaultParts[2]), 128<<20)
	if e != nil || fmt.Sprintf("%x", sha256.Sum256([]byte(raw))) != b.Hashes[2] || json.Unmarshal([]byte(raw), &m) != nil || len(m.Files) == 0 || !v.safeBase(b) {
		return 0, vaultInvalid
	}
	const limit = uint64(1 << 60)
	n := b.Last - b.First + 1
	if n > limit/b.Segment || segments > limit/b.Segment-n {
		return 0, vaultInvalid
	}
	total := (n + segments) * b.Segment
	for _, entry := range m.Files {
		if entry.Size < 0 || uint64(entry.Size) > limit-total {
			return 0, vaultInvalid
		}
		total += uint64(entry.Size)
	}
	return total + total/4 + reserve, nil
}

func (v vaultEngine) plan(b vaultBase, at time.Time, actor, drive string, free uint64) (restorePlan, error) {
	var p restorePlan
	if !validDrive(drive) || actor == "" || at.Nanosecond() != 0 || at.After(time.Now()) {
		return p, errProof
	}
	files, e := v.walFiles()
	if e != nil {
		return p, e
	}
	w, e := v.window(b, files)
	if e != nil {
		return p, e
	}
	if at.Unix() < w.From || at.Unix() > w.Until {
		return p, errLogGap
	}
	need, e := v.budget(b, w.Segments)
	if e != nil {
		return p, e
	}
	p = restorePlan{check: RecoveryCheck{Drive: drive, Need: need, Free: free, Segments: w.Segments}, cfg: v.cfg, base: b, actor: actor, target: at, end: b.Last + w.Segments}
	if free < need {
		return p, errSpace
	}
	if v.verifyBase(b) != nil {
		return p, vaultInvalid
	}
	for n := b.Last + 1; n <= p.end; n++ {
		a, e := v.checkLog(files[n], n)
		if e != nil {
			return p, e
		}
		p.digests = append(p.digests, a.Hash)
	}
	p.expires = time.Now().Add(10 * time.Minute)
	p.check.Token = randomText(24)
	return p, nil
}

func validDrive(s string) bool { return len(s) == 1 && s[0] >= 'C' && s[0] <= 'Z' }

// Extract only ordinary files in a newly created private directory. The
// caller verifies the compressed stream against the receipt before launch.
func unpackBase(file, dir, digest string, wal bool, maxBytes uint64) error {
	if _, e := archiveInfo(file); e != nil {
		return vaultInvalid
	}
	src, e := os.Open(file)
	if e != nil {
		return vaultInvalid
	}
	defer src.Close()
	sum := sha256.New()
	z, e := gzip.NewReader(io.TeeReader(src, sum))
	if e != nil {
		return vaultInvalid
	}
	defer z.Close()
	r := tar.NewReader(z)
	for {
		h, e := r.Next()
		if e == io.EOF {
			break
		}
		if e != nil {
			return vaultInvalid
		}
		name := strings.TrimSuffix(h.Name, "/")
		if h.Typeflag == tar.TypeDir {
			name = strings.TrimPrefix(name, "./")
		}
		if !filepath.IsLocal(name) || name == "." || strings.ContainsAny(name, "\\:") || filepath.ToSlash(filepath.Clean(name)) != name || h.Size < 0 || uint64(h.Size) > maxBytes {
			return vaultInvalid
		}
		for _, part := range strings.Split(name, "/") {
			if strings.HasSuffix(part, ".") || strings.HasSuffix(part, " ") {
				return vaultInvalid
			}
		}
		if wal && !walName.MatchString(name) && name != "archive_status" && !strings.HasPrefix(name, "archive_status/") {
			return vaultInvalid
		}
		if !wal && (name == "tablespace_map" && h.Size != 0 || strings.HasPrefix(name, "pg_tblspc/") || name == "postmaster.pid" || name == "standby.signal" || name == "recovery.signal") {
			return vaultInvalid
		}
		path := filepath.Join(dir, name)
		switch h.Typeflag {
		case tar.TypeDir:
			if os.MkdirAll(path, 0700) != nil {
				return vaultAccess
			}
		case tar.TypeReg:
			if os.MkdirAll(filepath.Dir(path), 0700) != nil {
				return vaultAccess
			}
			dest, e := os.OpenFile(path, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
			if e != nil {
				return vaultAccess
			}
			n, e := io.Copy(dest, r)
			if dest.Close() != nil || e != nil || n != h.Size {
				return vaultInvalid
			}
			maxBytes -= uint64(n)
		default:
			return vaultInvalid
		}
	}
	if _, e := io.Copy(io.Discard, z); e != nil || fmt.Sprintf("%x", sum.Sum(nil)) != digest {
		return vaultInvalid
	}
	return nil
}
