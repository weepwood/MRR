package main

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"os"
	"path"
	"path/filepath"
	"regexp"
	"sort"
	"strconv"
	"strings"
)

var walName = regexp.MustCompile(`^[0-9A-F]{24}$`)

func segmentOK(n uint64) bool { return n >= 1<<20 && n <= 1<<30 && n&(n-1) == 0 }
func walNumber(name string, seg uint64) (uint64, uint64, bool) {
	if !segmentOK(seg) || !walName.MatchString(name) {
		return 0, 0, false
	}
	t, _ := strconv.ParseUint(name[:8], 16, 32)
	high, _ := strconv.ParseUint(name[8:16], 16, 32)
	low, _ := strconv.ParseUint(name[16:], 16, 32)
	per := uint64(1) << 32 / seg
	return t, high*per + low, t > 0 && low < per
}
func lsnValue(s string) (uint64, bool) {
	a, b, ok := strings.Cut(s, "/")
	if !ok {
		return 0, false
	}
	hi, e := strconv.ParseUint(a, 16, 32)
	lo, f := strconv.ParseUint(b, 16, 32)
	return hi<<32 | lo, e == nil && f == nil
}
func connectedWAL(first, through uint64, nums []uint64) bool {
	if through < first {
		return false
	}
	sort.Slice(nums, func(i, j int) bool { return nums[i] < nums[j] })
	for _, n := range nums {
		if n < first {
			continue
		}
		if first == through {
			break
		}
		if n != first {
			return false
		}
		first++
	}
	return first == through
}
func saveVault(home, name string, value any) error {
	if !vaultDir(home) {
		return vaultAccess
	}
	raw, e := json.Marshal(value)
	if e != nil || len(raw) > 1<<20 {
		return vaultInvalid
	}
	return storeRecord(home, name, string(raw))
}
func loadVault(home, name string, out any) error {
	file := filepath.Join(home, name)
	if !vaultDir(home) {
		return vaultAccess
	}
	raw, e := readRegular(file, 1<<20)
	if e != nil {
		return e
	}
	if !privatePath(file, false) || json.Unmarshal([]byte(raw), out) != nil {
		return vaultInvalid
	}
	return nil
}

type vaultBase struct {
	CompletedUTC                   string
	ID, Chain, System              string
	Timeline, Segment, First, Last uint64
	Bytes                          int64
	Hashes                         [3]string
}

var vaultParts = [3]string{"base.tar.gz", "pg_wal.tar.gz", "backup_manifest"}

type manifestFile struct {
	Path, Checksum string
	Size           int64
	Algorithm      string `json:"Checksum-Algorithm"`
}
type physicalManifest struct {
	Version int `json:"PostgreSQL-Backup-Manifest-Version"`
	Files   []manifestFile
	Ranges  []struct {
		Timeline uint64
		Start    string `json:"Start-LSN"`
		End      string `json:"End-LSN"`
	} `json:"WAL-Ranges"`
	Digest string `json:"Manifest-Checksum"`
}

// Hash compressed bytes during verification, with bounded memory per item.
// File paths are only compared with the manifest. No tar entry is extracted.
func (v vaultEngine) checkTar(ctx context.Context, dir, id string) (vaultBase, error) {
	b := vaultBase{ID: id, Chain: v.cfg.ID, System: v.cfg.System, Timeline: v.cfg.Timeline, Segment: v.cfg.Segment}

	if !segmentOK(b.Segment) || !vaultDir(dir) {
		return b, vaultInvalid
	}
	file := filepath.Join(dir, vaultParts[2])
	if _, e := archiveInfo(file); e != nil {
		return b, vaultInvalid
	}
	raw, e := readRegular(file, 128<<20)
	var m physicalManifest
	end := strings.LastIndex(raw, "\n\"Manifest-Checksum\"")
	if e != nil || end < 0 || json.Unmarshal([]byte(raw), &m) != nil || m.Version != 1 || len(m.Ranges) != 1 || m.Ranges[0].Timeline != b.Timeline || fmt.Sprintf("%x", sha256.Sum256([]byte(raw[:end+1]))) != m.Digest {
		return b, vaultInvalid
	}
	b.Hashes[2] = fmt.Sprintf("%x", sha256.Sum256([]byte(raw)))
	b.Bytes = int64(len(raw))
	start, ok := lsnValue(m.Ranges[0].Start)
	last, valid := lsnValue(m.Ranges[0].End)
	if !valid || !ok || start >= last {
		return b, vaultInvalid
	}
	b.First, b.Last = start/b.Segment, (last-1)/b.Segment
	needed := make(map[string]manifestFile, len(m.Files))
	for _, entry := range m.Files {
		if entry.Path == "" || entry.Size < 0 || entry.Algorithm != "SHA256" || !validHash(entry.Checksum) || needed[entry.Path].Path != "" {
			return b, vaultInvalid
		}
		needed[entry.Path] = entry
	}
	for _, required := range []string{"PG_VERSION", "backup_label", "global/pg_control"} {
		if needed[required].Path == "" {
			return b, vaultInvalid
		}
	}
	var segments []uint64
	for i, name := range vaultParts[:2] {
		fpath := filepath.Join(dir, name)
		fi, e := archiveInfo(fpath)
		if e != nil {
			return b, vaultInvalid
		}
		f, e := os.Open(fpath)
		if e != nil {
			return b, vaultInvalid
		}
		defer f.Close()
		h := sha256.New()
		z, e := gzip.NewReader(io.TeeReader(f, h))
		if e != nil {
			return b, vaultInvalid
		}
		tr := tar.NewReader(z)
		for {
			if ctx.Err() != nil {
				return b, vaultInvalid
			}
			ent, err := tr.Next()
			if err == io.EOF {
				break
			}
			if err != nil {
				return b, vaultInvalid
			}
			if ent.Typeflag == tar.TypeDir {
				continue
			}
			if ent.Typeflag != tar.TypeReg || ent.Name != path.Clean(ent.Name) || strings.ContainsAny(ent.Name, "\\:") || strings.HasPrefix(ent.Name, "/") || strings.HasPrefix(ent.Name, "../") {
				return b, vaultInvalid
			}
			if i == 1 {
				if ent.Size == 0 && strings.HasPrefix(ent.Name, "archive_status/") && strings.HasSuffix(ent.Name, ".done") && walName.MatchString(strings.TrimSuffix(strings.TrimPrefix(ent.Name, "archive_status/"), ".done")) {
					continue
				}
				t, n, ok := walNumber(ent.Name, b.Segment)
				if !ok || t != b.Timeline || ent.Size != int64(b.Segment) || !v.verifySegment(tr, n) {
					return b, vaultInvalid
				}
				segments = append(segments, n)
				continue
			}
			entry, ok := needed[ent.Name]
			if !ok || entry.Size != ent.Size {
				return b, vaultInvalid
			}
			sum := sha256.New()
			reader := io.TeeReader(tr, sum)
			if ent.Name == "global/pg_control" {
				var system uint64
				if binary.Read(reader, binary.LittleEndian, &system) != nil || strconv.FormatUint(system, 10) != b.System {
					return b, vaultInvalid
				}
			}
			if ent.Name == "PG_VERSION" {
				ver, err := io.ReadAll(io.LimitReader(reader, 10))
				if err != nil || !bytes.Equal(bytes.TrimSpace(ver), []byte("16")) {
					return b, vaultInvalid
				}
			}
			if _, err = io.Copy(io.Discard, reader); err != nil || fmt.Sprintf("%x", sum.Sum(nil)) != entry.Checksum {
				return b, vaultInvalid
			}
			delete(needed, ent.Name)
		}
		if _, err := io.Copy(io.Discard, z); err != nil || z.Close() != nil {
			return b, vaultInvalid
		}
		b.Hashes[i] = fmt.Sprintf("%x", h.Sum(nil))
		b.Bytes += fi.Size()
	}
	if len(needed) != 0 || !connectedWAL(b.First, b.Last+1, segments) {
		return b, vaultInvalid
	}
	return b, nil
}
func (v vaultEngine) verifySegment(r io.Reader, n uint64) bool {
	var head [40]byte
	if _, e := io.ReadFull(r, head[:]); e != nil {
		return false
	}
	le := binary.LittleEndian
	if le.Uint16(head[2:])&2 == 0 || uint64(le.Uint32(head[4:])) != v.cfg.Timeline || le.Uint64(head[8:]) != n*v.cfg.Segment || strconv.FormatUint(le.Uint64(head[24:]), 10) != v.cfg.System || uint64(le.Uint32(head[32:])) != v.cfg.Segment {
		return false
	}
	size, e := io.Copy(io.Discard, io.LimitReader(r, int64(v.cfg.Segment)-39))
	return e == nil && size == int64(v.cfg.Segment)-40
}
func (v vaultEngine) bases() ([]vaultBase, error) {
	dir := v.chain()
	if !vaultDir(dir) {
		return nil, vaultAccess
	}
	ids, e := recordIDs(dir, "base-", "")
	if e != nil {
		return nil, e
	}
	var out []vaultBase
	for _, id := range ids {
		var b vaultBase
		d := v.basePath(id)
		if loadVault(d, "verified.json", &b) != nil || b.ID != id || b.System != v.cfg.System || b.Timeline != v.cfg.Timeline || b.Segment != v.cfg.Segment || b.Chain != v.cfg.ID || b.First > b.Last || b.Bytes <= 0 {
			return nil, vaultInvalid
		}
		var size int64
		for i, name := range vaultParts {
			fi, e := archiveInfo(filepath.Join(d, name))
			if e != nil || !validHash(b.Hashes[i]) {
				return nil, vaultInvalid
			}
			size += fi.Size()
		}
		if size != b.Bytes {
			return nil, vaultInvalid
		}
		out = append(out, b)
	}
	return out, nil
}
func (v vaultEngine) verifyBase(b vaultBase) error {
	if recordTime(b.ID) == "" {
		return vaultInvalid
	}
	d := v.basePath(b.ID)
	entries, e := os.ReadDir(d)
	if e != nil || len(entries) != 4 || !vaultDir(d) {
		return vaultInvalid
	}
	for i, name := range vaultParts {
		hash, _, e := hashArchive(filepath.Join(d, name))
		if e != nil || hash != b.Hashes[i] {
			return vaultInvalid
		}
	}
	return nil
}
func (v vaultEngine) walFiles() (map[uint64]string, error) {
	dir := v.walDir()
	if !vaultDir(dir) {
		return nil, vaultAccess
	}
	files, e := os.ReadDir(dir)
	if e != nil {
		return nil, vaultInvalid
	}
	out := make(map[uint64]string)
	for _, f := range files {
		name := f.Name()
		if !strings.HasSuffix(name, ".gz") {
			continue
		}
		t, n, ok := walNumber(strings.TrimSuffix(name, ".gz"), v.cfg.Segment)
		if !ok || t != v.cfg.Timeline || !f.Type().IsRegular() {
			return nil, vaultInvalid
		}
		out[n] = filepath.Join(dir, name)
	}
	return out, nil
}
func (v vaultEngine) continuous(b vaultBase, p vaultProbe) bool {
	if !p.Stream || p.Lag > v.cfg.Segment || p.Current < b.Last {
		return false
	}
	files, e := v.walFiles()
	if e != nil {
		return false
	}
	return v.coveredFiles(b, p, files)
}
func (v vaultEngine) coveredFiles(b vaultBase, p vaultProbe, files map[uint64]string) bool {
	if !p.Stream || p.Lag > v.cfg.Segment || p.Current < b.Last {
		return false
	}
	var nums []uint64
	for n := range files {
		nums = append(nums, n)
	}
	// pg_basebackup -X stream already includes b.First ... b.Last.
	return p.Current == b.Last || connectedWAL(b.Last+1, p.Current, nums)
}

func (v vaultEngine) checkLog(file string, n uint64) (Archive, error) {
	var a Archive
	info, e := archiveInfo(file)
	if e != nil {
		return a, e
	}
	f, e := os.Open(file)
	if e != nil {
		return a, vaultInvalid
	}
	defer f.Close()
	h := sha256.New()
	z, e := gzip.NewReader(io.TeeReader(f, h))
	if e != nil || !v.verifySegment(z, n) || z.Close() != nil {
		return a, vaultInvalid
	}
	a.Size = info.Size()
	a.Hash = fmt.Sprintf("%x", h.Sum(nil))
	return a, nil
}

// One chain per explicit enrollment. Only the verified closed WAL segments
// strictly before the oldest surviving base may be retired. Never use mtime.
func (v vaultEngine) prune(ctx context.Context, newest vaultBase) (int, error) {
	k := v.cfg.Spec.Keep
	if k == 0 {
		return 0, nil
	}
	if !v.cfg.Enabled || k < 2 || k > 8 {
		return 0, vaultAccess
	}
	release, e := v.protectRecovery()
	if e != nil {
		return 0, e
	}
	defer release()
	bases, e := v.bases()
	if e != nil || len(bases) == 0 || bases[0] != newest {
		return 0, vaultInvalid
	}
	if len(bases) <= k {
		return 0, nil
	}
	for i, b := range bases {
		if ctx.Err() != nil || i > 0 && (b.Last >= bases[i-1].First || b.ID[:16] >= bases[i-1].ID[:16]) || v.verifyBase(b) != nil {
			return 0, vaultInvalid
		}
	}
	probe, e := v.inspect(ctx, false)
	if e != nil || !v.continuous(bases[k-1], probe) {
		return 0, vaultInvalid
	}
	files, e := v.walFiles()
	if e != nil {
		return 0, e
	}
	stale := map[string]Archive{}
	for n, path := range files {
		if ctx.Err() != nil {
			return 0, vaultInvalid
		}
		a, e := v.checkLog(path, n)
		if e != nil {
			return 0, e
		}
		if n < bases[k-1].First {
			stale[path] = a
		}
	}
	// First remove the expired bases, then their superseded logs. A failed
	// retirement can leave extra files but cannot shorten a kept WAL chain.
	count := 0
	for i := len(bases) - 1; i >= k; i-- {
		b := bases[i]
		if ctx.Err() != nil {
			return count, vaultInvalid
		}
		d := v.basePath(b.ID)
		retired := filepath.Join(v.chain(), "retired-"+b.ID)
		if _, e = os.Lstat(retired); !os.IsNotExist(e) || os.Rename(d, retired) != nil {
			return count, vaultInvalid
		}
		for j, part := range vaultParts {
			file := filepath.Join(retired, part)
			fi, e := archiveInfo(file)
			if e != nil || removeVerifiedDump(file, Archive{Hash: b.Hashes[j], Size: fi.Size()}) != nil {
				return count, vaultInvalid
			}
		}
		count++
	}
	for path, a := range stale {
		if ctx.Err() != nil || removeVerifiedDump(path, a) != nil {
			return count, vaultInvalid
		}
	}
	return count, nil
}
