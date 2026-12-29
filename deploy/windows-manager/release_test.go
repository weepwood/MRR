package main

import (
	"bytes"
	"crypto/sha256"
	"debug/pe"
	"errors"
	"fmt"
	"io"
	"mrr.local/manager/internal/pgdist"
	"mrr.local/manager/internal/webview2"
	"os"
	"path/filepath"
	"testing"
)

// Exercise the real package reader against the final artifact. This is a
// release gate in CI, with no execution of binaries from the archive.
func TestReleaseArchive(t *testing.T) {
	archive, exe := os.Getenv("MRR_MANAGER_TEST_ZIP"), os.Getenv("MRR_MANAGER_TEST_EXE")
	if archive == "" && exe == "" {
		t.Skip("set the assembled ZIP and reference EXE in release CI")
	}
	if archive == "" || exe == "" {
		t.Fatal("incomplete release inputs")
	}
	dir := t.TempDir()
	pkg, e := extractPackage(archive, dir, "", func(line string) { t.Log(line) })
	if e != nil {
		t.Fatal(e)
	}
	if e = upgradeAllowed(pkg.Manifest, manifest{}); e != nil {
		t.Fatal(e)
	}
	if e = verifyRuntime(dir); e != nil {
		t.Fatal(e)
	}
	path := filepath.Join(dir, "MRR-Manager.exe")
	actual, e := os.ReadFile(path)
	if e != nil {
		t.Fatal("missing EXE at ZIP root")
	}
	built, e := os.Open(exe)
	if e != nil {
		t.Fatal(e)
	}
	defer built.Close()
	hash := sha256.New()
	n, e := io.Copy(hash, built)
	digest := sha256.Sum256(actual)
	if e != nil || n != int64(len(actual)) || !bytes.Equal(hash.Sum(nil), digest[:]) {
		t.Fatal("ZIP manager differs from this run's build")
	}
	if n > managerCopyLimit {
		t.Fatal("packaged manager exceeds first-install copy limit")
	}
	if e := verifyBundledInstaller(actual, filepath.Join("build", webview2.Name)); e != nil {
		t.Fatal(e)
	}
	payload, err := os.ReadFile("build/pg16.zip")
	if err != nil || fmt.Sprintf("%x", sha256.Sum256(payload)) != pgdist.Payload || !bytes.Contains(actual, payload) {
		t.Fatal("missing or unverified PG16 runtime")
	}
	t.Log("Verified embedded PostgreSQL 16.16", pgdist.Payload)
	t.Log("Verified embedded Microsoft WebView2 x64", webview2.Version, webview2.Digest)
	if !bytes.Contains(actual, []byte(pkg.Manifest.Version+"@"+pkg.Manifest.Commit)) {
		t.Fatal("manager build and package manifest identify different releases")
	}
	image, e := pe.Open(path)
	if e != nil {
		t.Fatal("invalid PE image")
	}
	defer image.Close()
	header, ok := image.OptionalHeader.(*pe.OptionalHeader64)
	if !ok || header.Subsystem != pe.IMAGE_SUBSYSTEM_WINDOWS_GUI || image.Machine != pe.IMAGE_FILE_MACHINE_AMD64 || image.Section(".rsrc") == nil {
		t.Fatal("expected Windows x64 GUI with resources")
	}
	for _, file := range []string{"MRR-Manager-README.md", "MRR-Manager-LICENSES.txt"} {
		if body, e := smallFile(filepath.Join(dir, file)); e != nil || body == "" {
			t.Fatalf("missing %s", file)
		}
	}
	if e = unpackDriver(filepath.Join(dir, "backend/mrr-backend.jar"), filepath.Join(t.TempDir(), "driver.jar")); e != nil {
		t.Fatal(e)
	}
	delta, e := validateEdits(setupInput(), values{}, true)
	if e != nil {
		t.Fatal(e)
	}
	// Render templates in a throwaway folder. No JDK, service or live database is used.
	if e = prepareInstance(filepath.Join(t.TempDir(), "prepared"), "C:/MRR", dir, "C:/Java/jdk-21", delta, setupPorts); e != nil {
		t.Fatal(e)
	}
	// Render the same archived templates for an installation with no default ports.
	custom, err := validateEdits(setupInput(), values{}, true)
	if err != nil {
		t.Fatal(err)
	}
	if err = prepareInstance(filepath.Join(t.TempDir(), "custom"), "C:/MRR", dir, "C:/Java/jdk-21", custom, portPlan{"8088", "28045", "28046"}); err != nil {
		t.Fatal(err)
	}
	t.Log("Verified custom gateway, application, management and health-check ports")
	t.Logf("Validated %d files for MRR %s", pkg.Files, pkg.Manifest.Version)
}

// Locate the actual contiguous go:embed payload, then hash all of it. Neither
// the filename nor a digest string present in the PE is sufficient.
func verifyBundledInstaller(manager []byte, source string) error {
	f, e := os.Open(source)
	if e != nil {
		return e
	}
	defer f.Close()
	header := make([]byte, 4096)
	if _, e = io.ReadFull(f, header); e != nil {
		return e
	}
	start := bytes.Index(manager, header)
	if start < 0 || len(manager)-start < webview2.Size {
		return errors.New("manager lacks the full offline WebView2 payload")
	}
	return webview2.Verify(bytes.NewReader(manager[start : start+webview2.Size]))
}
