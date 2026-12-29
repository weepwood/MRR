package main

import (
	"crypto/sha256"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"testing"
)

func addInstallFiles(t *testing.T, data map[string]string, mode string) {
	t.Helper()
	base := os.Getenv("MRR_MANAGER_TEMPLATES")
	if base == "" {
		t.Skip("requires tracked Windows templates")
	}
	for _, dir := range []string{"templates", "services", "."} {
		parent := filepath.Join(filepath.Dir(base), dir)
		entries, e := os.ReadDir(parent)
		if e != nil {
			t.Fatal(e)
		}
		for _, item := range entries {
			if item.IsDir() {
				continue
			}
			if dir == "." && item.Name() != "install.ps1" && !slices.Contains(fallbackFiles, item.Name()) {
				continue
			}
			raw, e := os.ReadFile(filepath.Join(parent, item.Name()))
			if e != nil {
				t.Fatal(e)
			}
			data[filepath.ToSlash(filepath.Join("deploy/windows", dir, item.Name()))] = string(raw)
		}
	}
	data["runtime/nginx/conf/mime.types"] = "fixture"
	data["runtime/SHA256SUMS"] = ""
	for k, v := range data {
		if strings.HasPrefix(k, "runtime/") && k != "runtime/SHA256SUMS" {
			data["runtime/SHA256SUMS"] += fmt.Sprintf("%x  %s\n", sha256.Sum256([]byte(v)), strings.TrimPrefix(k, "runtime/"))
		}
	}
	if mode == "runtime" {
		data["runtime/nginx/nginx.exe"] = "changed"
	}
}

type fakeInstaller struct {
	*fakePC
	reject     string
	registered int
	scheduled  bool
}

func (p *fakeInstaller) preflight(root, java string) error {
	if !p.locked || p.reject == "jdk" || java == "" {
		return errors.New("jdk")
	}
	return nil
}
func (p *fakeInstaller) database(java, stage, tmp string, v values) error {
	if p.reject == "database" {
		return errors.New("test denied")
	}
	return nil
}
func (p *fakeInstaller) register(root, id string) error {
	if p.reject == id {
		return errors.New("registration denied")
	}
	p.registered++
	p.services[id] = service{root: root, state: stopped}
	return nil
}
func (p *fakeInstaller) rotation(root string) error { p.scheduled = true; return nil }

func installFixture(t *testing.T, mode string) (*fakeInstaller, task, values) {
	t.Helper()
	pc, q := environment(t)
	pc.root = filepath.Join(filepath.Dir(pc.root), "FreshMRR")
	for _, id := range []string{backend, gateway} {
		pc.services[id] = service{state: "未安装"}
	}
	installer := &fakeInstaller{fakePC: pc}
	q.root = pc.root
	q.pc = installer
	path := fixtureZip(t, fixture(t, "1.2.18"), mode)
	var e error
	q.chosen, e = extractPackage(path, t.TempDir(), "", q.log)
	if e != nil {
		t.Fatal(e)
	}
	return installer, q, setupInput()
}
func setupInput() values {
	v := values{}
	for _, f := range formFields {
		v[f.key] = f.initial
	}
	v[javaKey] = `C:\Program Files\Java\jdk-21`
	v[dbPass] = "synthetic_DB"
	v[imageUser] = "synthetic_name"
	v[imagePass] = "synthetic_img"
	return v
}
func TestInstallFromRepository(t *testing.T) {
	p, q, v := installFixture(t, "setup")
	if e := q.install(v); e != nil {
		t.Fatal(e)
	}
	if p.locked || p.registered != 2 || !p.scheduled || len(p.calls) != 2 {
		t.Fatal("registration, task or start mismatch")
	}
	state := inspect(p, p.root)
	if !state.running() || state.identity != "一致" || !state.config.ready() || state.current.Version != "1.2.18" || state.entry != "首页及探针可达" {
		t.Fatal("instance not ready")
	}
	sec := readProps(filepath.Join(p.root, secretFile)).values
	for k, size := range map[string]int{"JWT_SECRET_KEY": 64, "aes.secret.key": 32, "mrr.oss.vault.key": 43, "mrr.integration.clients[0].secret": 64} {
		if len(sec[k]) != size {
			t.Fatal("missing generated key", k)
		}
	}
	if sec[dbPass] != v[dbPass] || sec[imagePass] != v[imagePass] || sec["JWT_SECRET_KEY"] == sec["mrr.integration.clients[0].secret"] {
		t.Fatal("incorrect credentials")
	}
	credential, e := smallFile(filepath.Join(p.root, "secrets/initial-admin-password.txt"))
	if e != nil || len(strings.TrimSpace(credential)) != 32 {
		t.Fatal("bootstrap missing")
	}
	for _, path := range []string{"ops/MRR-Manager.exe", "ops/rotate-nginx-logs.ps1", "ops/services/mrr-backend.xml", "ops/services/mrr-gateway.exe", "runtime/nginx/conf/mime.types", "shared/maintenance.html"} {
		if _, e := os.Stat(filepath.Join(p.root, path)); e != nil {
			t.Fatal(path)
		}
	}
	if q.install(v) == nil || readProps(filepath.Join(p.root, secretFile)).values["JWT_SECRET_KEY"] != sec["JWT_SECRET_KEY"] {
		t.Fatal("reinstalled over existing instance")
	}
}
func TestFreshInstallStopsEarly(t *testing.T) {
	for _, bad := range []string{"path", "foreign", "port", "jdk", "denied", "locked", "database", "runtime", "changed", "empty", "gateway"} {
		t.Run(bad, func(t *testing.T) {
			mode := "setup"
			if bad == "runtime" {
				mode = "runtime"
			}
			pc, q, v := installFixture(t, mode)
			switch bad {
			case "path":
				mustWrite(t, filepath.Join(pc.root, "keep"), "untouched")
			case "foreign":
				pc.services[backend] = service{state: stopped, root: t.TempDir()}
			case "port":
				pc.occupied = true
			case "denied":
				pc.denied = true
			case "locked":
				pc.locked = true
			case "empty":
				v[imagePass] = ""
			case "changed":
				mustWrite(t, q.chosen.Path, "replaced")
			case "gateway":
				pc.reject = gateway
			default:
				pc.reject = bad
			}
			e := q.install(v)
			if e == nil || len(pc.calls) != 0 || pc.scheduled || strings.Contains(e.Error(), "synthetic") {
				t.Fatal("unexpected setup changes")
			}
			if bad == "gateway" {
				if !plainDir(pc.root) || pc.registered != 1 {
					t.Fatal("partial install evidence missing")
				}
			} else if bad == "path" {
				if !exactFile(filepath.Join(pc.root, "keep"), "untouched") {
					t.Fatal("existing path overwritten")
				}
			} else if !freshTarget(pc.root) || pc.registered != 0 {
				t.Fatal("premature installation")
			}
		})
	}
}
