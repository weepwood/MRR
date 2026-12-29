"""Package the same read-only Wails preview for macOS and/or Windows."""
import argparse
import os
from pathlib import Path
import plistlib
import shutil
import subprocess
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent


def run(args, cwd=HERE, env=None):
    subprocess.run(args, cwd=cwd, env=env, check=True)


def compile_view():
    run(["node", "node_modules/vite/bin/vite.js", "build", "--configLoader", "native"])


def notices(root, env):
    modules = subprocess.check_output(
        ["go", "list", "-tags", "desktop,production", "-deps", "-f",
         "{{if .Module}}{{.Module.Dir}}{{end}}", "."], cwd=root, env=env, text=True
    )
    result = []
    go = Path(subprocess.check_output(["go", "env", "GOROOT"], cwd=root, text=True).strip())
    result.append("Go\n"+(go / "LICENSE").read_text())
    for path in [HERE / "node_modules/vue", HERE / "node_modules/lucide-vue-next",
                 *[Path(s) for s in sorted(set(modules.strip().splitlines())) if s and Path(s) != root]]:
        if not path.is_dir():
            continue
        for file in sorted(path.iterdir()):
            if file.is_file() and file.name.lower().split(".")[0] in ("license", "licence", "copying", "patents", "notice"):
                result.append(path.parent.name+"/"+path.name+"\n"+file.read_text(errors="replace"))
    return "\n\n".join(result)


def build(target, output, prebuilt=False):
    if not prebuilt:
        compile_view()
    if not (HERE / "web/index.html").is_file():
        raise RuntimeError("Build Vue first")
    output.mkdir(parents=True, exist_ok=True)
    mac = target in ("mac", "both")
    windows = target in ("windows", "both")
    if mac and (output / "MRR-Preview.app").exists():
        raise RuntimeError("Choose an empty output directory for the new app")
    with tempfile.TemporaryDirectory(prefix="mrr-preview-") as staging:
        root = Path(staging)
        for f in ("go.mod", "go.sum", "main.go", "verify.go", "verify_test.go"):
            shutil.copy2(HERE / f, root / f)
        # Only the parser, ZIP verifier and form validation are shared.
        for f in ("config.go", "fields.go", "package.go"):
            shutil.copy2(HERE.parent / f, root / f)
        shutil.copytree(HERE / "web", root / "web")
        env = dict(os.environ, GOWORK="off")
        if mac:
            env.update(MACOSX_DEPLOYMENT_TARGET="13.0",
                       CGO_LDFLAGS="-framework UniformTypeIdentifiers -mmacosx-version-min=13.0",
                       CGO_CFLAGS="-O2 -mmacosx-version-min=13.0 -Wno-deprecated-declarations")
        run(["go", "mod", "verify"], root, env)
        run(["go", "vet", "-tags", "desktop,production", "."], root, env)
        run(["go", "test", "-tags", "desktop,production", "-count=1", "."], root, env)
        base = ["go", "build", "-trimpath", "-buildvcs=false", "-mod=readonly", "-tags", "desktop,production"]
        if mac:
            app = output / "MRR-Preview.app"
            folder = app / "Contents"
            binary = folder / "MacOS/MRR-Preview"
            resources = folder / "Resources"
            resources.mkdir(parents=True)
            binary.parent.mkdir()
            plist = dict(CFBundleName="MRR Preview", CFBundleDisplayName="MRR 部署管理中心 · 本地演练",
                         CFBundleExecutable=binary.name, CFBundleIdentifier="local.mrr.desktop.preview",
                         CFBundlePackageType="APPL", CFBundleVersion="2", CFBundleShortVersionString="0.2.0",
                         CFBundleIconFile="AppIcon.icns", LSMinimumSystemVersion="13.0",
                         CFBundleDevelopmentRegion="zh_CN", NSHighResolutionCapable=True,
                         NSPrincipalClass="NSApplication", NSDisableAutomaticTermination=True)
            (folder / "Info.plist").write_bytes(plistlib.dumps(plist))
            run(["go", "run", "icon.go", str(resources / "AppIcon.icns")])
            for arch in ("arm64", "amd64"):
                run(base + ["-ldflags=-s -w -buildid=", "-o", str(root / arch), "."], root,
                    dict(env, GOOS="darwin", GOARCH=arch, CGO_ENABLED="1"))
            run(["lipo", "-create", str(root / "arm64"), str(root / "amd64"), "-output", str(binary)])
            (resources / "LICENSES.txt").write_text(notices(root, env))
            run(["plutil", "-lint", str(folder / "Info.plist")])
            run(["codesign", "--force", "--sign", "-", "--timestamp=none", str(app)])
            run(["codesign", "--verify", "--strict", "--deep", str(app)])
            run(["ditto", "-c", "-k", "--keepParent", "--norsrc", str(app), str(output / "MRR-Preview-macOS.zip")])
        if windows:
            win = dict(env, GOOS="windows", GOARCH="amd64", CGO_ENABLED="0")
            exe = root / "MRR-Preview.exe"
            run(base + ["-ldflags=-s -w -buildid= -H=windowsgui", "-o", str(exe), "."], root, win)
            with zipfile.ZipFile(output / "MRR-Preview-Windows-x64.zip", "w", zipfile.ZIP_DEFLATED) as archive:
                archive.write(exe, exe.name)
                archive.writestr("LICENSES.txt", notices(root, win))


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--target", choices=["mac", "windows", "both"], default="mac")
    parser.add_argument("--output", type=Path, default=HERE / "build")
    parser.add_argument("--prebuilt", action="store_true", help="use the included compiled Vue assets")
    options = parser.parse_args()
    build(options.target, options.output.resolve(), options.prebuilt)
