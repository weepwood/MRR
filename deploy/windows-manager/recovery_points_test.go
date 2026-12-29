package main

import (
	"archive/tar"
	"bytes"
	"compress/gzip"
	"context"
	"crypto/sha256"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestRecoveryEvidence(t *testing.T) {
	b := localBinding{System: "100", OID: "42"}
	at := time.Unix(10, 0)
	line := "100|42|t|paused|on|9999999|off|pause"
	if stamp, ok := pausedEvidence(line, b, at); !ok || !stamp.Before(at) {
		t.Fatal("valid before target")
	}
	for _, change := range [][2]string{{"100", "101"}, {"42", "43"}, {"|t|", "|f|"}, {"paused", "not paused"}, {"on", "off"}, {"9999999", "10000000"}, {"9999999", "10000001"}, {"|off|", "|on|"}, {"|pause", "|promote"}} {
		if _, ok := pausedEvidence(strings.Replace(line, change[0], change[1], 1), b, at); ok {
			t.Fatal(change)
		}
	}
	old := vaultBase{Last: 5}
	files := map[uint64]string{4: "a", 6: "b", 7: "c", 9: "d"}
	if end, gap := logSpan(old, files); end != 7 || !gap {
		t.Fatal("bridged missing log")
	}
	files[8] = "e"
	if end, gap := logSpan(old, files); end != 9 || gap {
		t.Fatal("continuous segment ignored")
	}
	cfg := vaultConfig{ID: newID()}
	p := restorePlan{cfg: cfg, actor: "admin", base: old, end: 6, digests: []string{"hash"}, check: RecoveryCheck{Drive: "D", Token: "proof"}, expires: time.Now().Add(time.Minute)}
	if !p.matches("proof", "admin", cfg) || p.matches("wrong", "admin", cfg) || p.matches("proof", "other", cfg) || p.matches("proof", "admin", vaultConfig{}) {
		t.Fatal("invalid binding")
	}
	p.expires = time.Now().Add(-time.Second)
	if p.matches("proof", "admin", cfg) {
		t.Fatal("expired authorization")
	}
}

func TestRecoveryRotation(t *testing.T) {
	root := filepath.Join(t.TempDir(), "vault")
	if newPrivateDir(root) != nil {
		t.Fatal("private root")
	}
	v := vaultEngine{root: root, cfg: vaultConfig{Enabled: true, ID: newID(), Spec: VaultSpec{Keep: 2}}}
	if v.initChain() != nil {
		t.Fatal("chain")
	}
	release, err := v.protectRecovery()
	if err != nil {
		t.Fatal(err)
	}
	if _, err = v.prune(context.Background(), vaultBase{}); err != errPin {
		t.Fatal("concurrent cleanup", err)
	}
	release()
	second, err := v.protectRecovery()
	if err != nil {
		t.Fatal(err)
	}
	second()
}

func TestRecoveryUnpack(t *testing.T) {
	root := t.TempDir()
	for i, name := range []string{"../escape", "/escape", "D:/absolute", "a\\b", "file:stream", "tablespace_map", "pg_tblspc/5", "postmaster.pid", "standby.signal", "recovery.signal", "ends./x", "link", "valid/path"} {
		var buf bytes.Buffer
		gz := gzip.NewWriter(&buf)
		tw := tar.NewWriter(gz)
		hdr := &tar.Header{Name: name, Mode: 0600, Size: 1, Typeflag: tar.TypeReg}
		if name == "link" {
			hdr.Typeflag = tar.TypeSymlink
			hdr.Linkname = "../escape"
			hdr.Size = 0
		}
		if tw.WriteHeader(hdr) != nil {
			t.Fatal(name)
		}
		if hdr.Size > 0 {
			if _, err := tw.Write([]byte("a")); err != nil {
				t.Fatal(err)
			}
		}
		if tw.Close() != nil || gz.Close() != nil {
			t.Fatal("tar close")
		}
		archive := filepath.Join(root, fmt.Sprintf("a%d.gz", i))
		if writeNew(archive, buf.String()) != nil {
			t.Fatal("archive")
		}
		digest := fmt.Sprintf("%x", sha256.Sum256(buf.Bytes()))
		folder := t.TempDir()
		err := unpackBase(archive, folder, digest, false, 1)
		if name != "valid/path" {
			if err == nil {
				t.Fatal("unsafe entry", name)
			}
			continue
		}
		if err != nil {
			t.Fatal(err)
		}
		if unpackBase(archive, t.TempDir(), "wrong", false, 1) == nil || unpackBase(archive, t.TempDir(), digest, false, 0) == nil || unpackBase(archive, t.TempDir(), digest, true, 1) == nil || unpackBase(archive, folder, digest, false, 1) == nil {
			t.Fatal("digest, size, WAL or overwrite guard")
		}
	}
	if _, err := os.Lstat(filepath.Join(root, "escape")); !os.IsNotExist(err) {
		t.Fatal("escape")
	}
}
