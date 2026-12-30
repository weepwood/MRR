//go:build ignore

// Run with "go run build.go". Generate the three Windows resources in memory;
// there is no external C compiler, resource compiler or sidecar at runtime.
package main

import (
	"archive/zip"
	"bytes"
	"crypto/sha256"
	"debug/pe"
	"encoding/binary"
	"encoding/hex"
	"errors"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"io"
	"mrr.local/manager/internal/pgdist"
	"mrr.local/manager/internal/webview2"
	"net/http"
	"os"
	"os/exec"
	"path/filepath"
	"regexp"
	"strings"
	"time"
)

const manifest = `<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<assembly xmlns="urn:schemas-microsoft-com:asm.v1" manifestVersion="1.0">
 <assemblyIdentity type="win32" version="0.15.0.0" processorArchitecture="amd64" name="MRR.Manager"/>
 <description>MRR Windows Deployment Manager</description>
 <dependency><dependentAssembly><assemblyIdentity type="win32" name="Microsoft.Windows.Common-Controls" version="6.0.0.0" processorArchitecture="amd64" publicKeyToken="6595b64144ccf1df" language="*"/></dependentAssembly></dependency>
 <trustInfo xmlns="urn:schemas-microsoft-com:asm.v3"><security><requestedPrivileges><requestedExecutionLevel level="asInvoker" uiAccess="false"/></requestedPrivileges></security></trustInfo>
 <application xmlns="urn:schemas-microsoft-com:asm.v3"><windowsSettings>
 <dpiAware xmlns="http://schemas.microsoft.com/SMI/2005/WindowsSettings">true</dpiAware>
 <longPathAware xmlns="http://schemas.microsoft.com/SMI/2016/WindowsSettings">true</longPathAware>
 </windowsSettings></application>
</assembly>`

func check(err error) {
	if err != nil {
		panic(err)
	}
}
func icon() []byte {
	img := image.NewRGBA(image.Rect(0, 0, 64, 64))
	for y := 2; y < 62; y++ {
		for x := 2; x < 62; x++ {
			dx, dy := max(0, 17-x, x-46), max(0, 17-y, y-46)
			if dx*dx+dy*dy > 225 {
				continue
			}
			blue := color.RGBA{37, 99, 235, 255}
			ink := blue
			if x >= 12 && x <= 51 && y <= 48 && (y >= 22 || y >= 16 && x < 26+y-16) {
				ink = color.RGBA{255, 255, 255, 255}
				if x >= 29 && x <= 34 && y >= 26 && y <= 43 || y >= 32 && y <= 37 && x >= 23 && x <= 40 {
					ink = blue
				}
			}
			img.SetRGBA(x, y, ink)
		}
	}
	var output bytes.Buffer
	check(png.Encode(&output, img))
	return output.Bytes()
}

var order = binary.LittleEndian

func u16(b []byte, i, n int) { order.PutUint16(b[i:], uint16(n)) }
func u32(b []byte, i, n int) { order.PutUint32(b[i:], uint32(n)) }

// Standard PE resource directory: numeric type, name 1, neutral language, data.
func resources() []byte {
	pngData := icon()
	group := make([]byte, 20)
	u16(group, 2, 1)
	u16(group, 4, 1)
	group[6] = 64
	group[7] = 64
	u16(group, 10, 1)
	u16(group, 12, 32)
	u32(group, 14, len(pngData))
	u16(group, 18, 1)
	types := []int{3, 14, 24}
	data := [][]byte{pngData, group, []byte(manifest)}
	section := make([]byte, 40+3*64)
	u16(section, 14, 3)
	var relocs []byte
	for i, kind := range types {
		d := 40 + i*64
		u32(section, 16+8*i, kind)
		u32(section, 20+8*i, d|0x80000000)
		u16(section, d+14, 1)
		id := 1
		if kind == 14 {
			id = 3
		}
		u32(section, d+16, id)
		u32(section, d+20, (d+24)|0x80000000)
		u16(section, d+38, 1)
		u32(section, d+44, d+48)
		u32(section, d+48, len(section))
		u32(section, d+52, len(data[i]))
		rel := make([]byte, 10)
		u32(rel, 0, d+48)
		u16(rel, 8, 3) // IMAGE_REL_AMD64_ADDR32NB
		relocs = append(relocs, rel...)
		section = append(section, data[i]...)
		for len(section)%4 != 0 {
			section = append(section, 0)
		}
	}
	// COFF header, one .rsrc section, relocations and section symbol.
	hdr := make([]byte, 60)
	u16(hdr, 0, pe.IMAGE_FILE_MACHINE_AMD64)
	u16(hdr, 2, 1)
	u32(hdr, 8, 60+len(section)+len(relocs))
	u32(hdr, 12, 1)
	copy(hdr[20:], ".rsrc")
	u32(hdr, 36, len(section))
	u32(hdr, 40, 60)
	u32(hdr, 44, 60+len(section))
	u16(hdr, 52, 3)
	u32(hdr, 56, 0x40300040)
	symbol := make([]byte, 22)
	copy(symbol, ".rsrc")
	u16(symbol, 12, 1)
	symbol[16] = 3
	u32(symbol, 18, 4)
	return bytes.Join([][]byte{hdr, section, relocs, symbol}, nil)
}
func verify(name string) {
	f, err := pe.Open(name)
	check(err)
	defer f.Close()
	h := f.OptionalHeader.(*pe.OptionalHeader64)
	if f.Machine != pe.IMAGE_FILE_MACHINE_AMD64 || h.Subsystem != pe.IMAGE_SUBSYSTEM_WINDOWS_GUI {
		panic("not an x64 GUI executable")
	}
	r := f.Section(".rsrc")
	b, err := r.Data()
	check(err)
	if r.VirtualAddress != h.DataDirectory[2].VirtualAddress {
		panic("resource directory not registered")
	}
	for i := 0; i < 3; i++ {
		off := 40 + i*64 + 48
		addr := order.Uint32(b[off:]) - r.VirtualAddress
		size := order.Uint32(b[off+4:])
		if uint64(addr)+uint64(size) > uint64(len(b)) || size == 0 {
			panic("invalid resource")
		}
		if i == 2 && !bytes.Equal(b[addr:addr+size], []byte(manifest)) {
			panic("manifest mismatch")
		}
	}
	fmt.Println("Verified Wails Windows x64 GUI, application manifest and native icon.")
}

// Downloading is opt-in and confined to the build tool. Production binaries
// contain no URL-based installation path. Never overwrite an invalid cache.
func prepareInstaller(path string) error {
	if e := webview2.Check(path); !errors.Is(e, os.ErrNotExist) {
		return e
	}
	if e := os.MkdirAll(filepath.Dir(path), 0755); e != nil {
		return e
	}
	client := http.Client{Timeout: 10 * time.Minute, CheckRedirect: func(_ *http.Request, _ []*http.Request) error { return http.ErrUseLastResponse }}
	res, e := client.Get(webview2.Source)
	if e != nil {
		return e
	}
	defer res.Body.Close()
	if res.StatusCode != http.StatusOK {
		return fmt.Errorf("Microsoft WebView2 HTTP %d", res.StatusCode)
	}
	tmp, e := os.CreateTemp(filepath.Dir(path), "webview2-*.tmp")
	if e != nil {
		return e
	}
	defer os.Remove(tmp.Name())
	_, e = io.Copy(tmp, io.LimitReader(res.Body, webview2.Size+1))
	closeErr := tmp.Close()
	if e != nil {
		return e
	}
	if closeErr != nil {
		return closeErr
	}
	if e = webview2.Check(tmp.Name()); e != nil {
		return e
	}
	return os.Rename(tmp.Name(), path)
}

func main() {
	if len(os.Args) == 2 && os.Args[1] == "--prepare-postgres" {
		check(preparePostgres())
		return
	}
	installer := filepath.Join("build", webview2.Name)
	if len(os.Args) == 2 && os.Args[1] == "--prepare-webview2" {
		check(prepareInstaller(installer))
		fmt.Println("Verified Microsoft WebView2 x64 offline installer", webview2.Version, webview2.Digest)
		return
	}
	if err := pgdist.CheckPayload("build/pg16.zip"); err != nil {
		panic(fmt.Errorf("prepare verified PG16 with go run build.go --prepare-postgres: %w", err))
	}
	if err := webview2.Check(installer); err != nil {
		panic(fmt.Errorf("prepare verified offline payload with go run build.go --prepare-webview2: %w", err))
	}
	out := "MRR-Manager.exe"
	if len(os.Args) == 2 {
		out = os.Args[1]
	}
	tmp := "manager_resource_windows_amd64.syso"
	f, e := os.OpenFile(tmp, os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	check(e)
	defer os.Remove(tmp)
	_, e = f.Write(resources())
	check(e)
	check(f.Close())
	mode := "-mod=readonly"
	if _, e := os.Stat("vendor/modules.txt"); e == nil {
		mode = "-mod=vendor"
	}
	flags := "-ldflags=-s -w -H=windowsgui -buildid="
	if id := os.Getenv("MRR_MANAGER_RELEASE"); id != "" {
		if !regexp.MustCompile(`^[0-9]+\.[0-9]+\.[0-9]+@[0-9a-f]{40}$`).MatchString(id) {
			panic("invalid package identity")
		}
		flags += " -X main.bundleRelease=" + id
	}
	command := exec.Command("go", "build", "-tags=desktop,production,wv2runtime.error", mode, "-buildvcs=false", "-trimpath", flags, "-o", out, ".")
	command.Env = append(os.Environ(), "GOOS=windows", "GOARCH=amd64", "CGO_ENABLED=0")
	command.Stdout = os.Stdout
	command.Stderr = os.Stderr
	check(command.Run())
	verify(out)
	exe, e := os.Open(out)
	check(e)
	defer exe.Close()
	h := sha256.New()
	_, e = io.Copy(h, exe)
	check(e)
	fmt.Println(hex.EncodeToString(h.Sum(nil)) + "  " + filepath.Base(out))
}

// Keep the vendor's compressed bytes to make this independent of deflater versions.
func preparePostgres() error {
	if err := pgdist.CheckPayload("build/pg16.zip"); !os.IsNotExist(err) {
		return err
	}
	path := "build/pg16-source.zip"
	if e := os.MkdirAll("build", 0755); e != nil {
		return e
	}
	if _, e := os.Lstat(path); os.IsNotExist(e) {
		client := http.Client{Timeout: 12 * time.Minute, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
		res, e := client.Get(pgdist.Source)
		if e != nil {
			return e
		}
		defer res.Body.Close()
		if res.StatusCode != 200 {
			return fmt.Errorf("EDB HTTP %d", res.StatusCode)
		}
		f, e := os.CreateTemp("build", "edb-*")
		if e != nil {
			return e
		}
		defer os.Remove(f.Name())
		h := sha256.New()
		n, e := io.Copy(io.MultiWriter(f, h), io.LimitReader(res.Body, pgdist.Size+1))
		if f.Close() != nil || e != nil || n != pgdist.Size || hex.EncodeToString(h.Sum(nil)) != pgdist.Digest {
			return errors.New("invalid EDB download")
		}
		if e = os.Rename(f.Name(), path); e != nil {
			return e
		}
	}
	f, e := os.Open(path)
	if e != nil {
		return e
	}
	defer f.Close()
	h := sha256.New()
	n, e := io.Copy(h, io.LimitReader(f, pgdist.Size+1))
	if n != pgdist.Size || e != nil || hex.EncodeToString(h.Sum(nil)) != pgdist.Digest {
		return errors.New("unexpected PostgreSQL 16 source archive")
	}
	z, e := zip.NewReader(f, n)
	if e != nil {
		return e
	}
	var b bytes.Buffer
	out := zip.NewWriter(&b)
	for _, entry := range z.File {
		name, ok := strings.CutPrefix(entry.Name, "pgsql/")
		if !ok || !entry.Mode().IsRegular() {
			continue
		}
		if !strings.HasPrefix(name, "bin/") && !strings.HasPrefix(name, "share/") && !strings.HasPrefix(name, "lib/") && name != "server_license.txt" && name != "commandlinetools_3rd_party_licenses.txt" {
			continue
		}
		if !filepath.IsLocal(name) || strings.ContainsAny(name, ":\\") {
			return errors.New("invalid EDB path")
		}
		r, e := entry.OpenRaw()
		if e != nil {
			return e
		}
		raw, e := out.CreateRaw(&zip.FileHeader{Name: name, Method: entry.Method, CRC32: entry.CRC32, CompressedSize64: entry.CompressedSize64, UncompressedSize64: entry.UncompressedSize64, CompressedSize: entry.CompressedSize, UncompressedSize: entry.UncompressedSize})
		if e != nil {
			return e
		}
		if _, e = io.Copy(raw, r); e != nil {
			return e
		}
	}
	if e = out.Close(); e != nil {
		return e
	}
	digest := fmt.Sprintf("%x", sha256.Sum256(b.Bytes()))
	fmt.Println("PostgreSQL 16.16 runtime", digest, b.Len())
	if digest != pgdist.Payload {
		return errors.New("unrecognized runtime")
	}
	return os.WriteFile("build/pg16.zip", b.Bytes(), 0644)
}
