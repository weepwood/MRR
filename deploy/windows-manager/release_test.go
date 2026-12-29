package main

import (
	"bytes"
	"debug/pe"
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
	built, e := os.ReadFile(exe)
	if e != nil || !bytes.Equal(built, actual) {
		t.Fatal("ZIP manager differs from this run's build")
	}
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
	if e = prepareInstance(filepath.Join(t.TempDir(), "prepared"), "C:/MRR", dir, "C:/Java/jdk-21", delta); e != nil {
		t.Fatal(e)
	}
	t.Logf("Validated %d files for MRR %s", pkg.Files, pkg.Manifest.Version)
}
