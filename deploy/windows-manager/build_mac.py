"""Build and ad-hoc sign a universal local rehearsal app on macOS."""
import argparse
import os
from pathlib import Path
import plistlib
import subprocess
import tempfile

from licenses import HERE, notices


def run(*args, env=None):
    subprocess.run(args, cwd=HERE, env=env, check=True)


def build(out):
    out.mkdir(parents=True, exist_ok=True)
    run("npm", "run", "build:mac")
    source = HERE.parent.parent
    local = source.name == "Source" and (source.parent / ".mrr-local").is_file()
    with tempfile.TemporaryDirectory(dir=out if local else None) as temp:
        root = Path(temp)
        app = root / "MRR-Manager.app"
        folder = app / "Contents"
        binary = folder / "MacOS/MRR-Manager"
        resources = folder / "Resources"
        resources.mkdir(parents=True)
        binary.parent.mkdir()
        plist = dict(CFBundleName="MRR Manager", CFBundleDisplayName="MRR 部署管理中心 · 本地演练",
                     CFBundleExecutable=binary.name, CFBundleIdentifier="local.mrr.desktop.manager",
                     CFBundlePackageType="APPL", CFBundleVersion="18", CFBundleShortVersionString="0.15.0",
                     CFBundleIconFile="AppIcon.icns", LSMinimumSystemVersion="13.0",
                     CFBundleDevelopmentRegion="zh_CN", NSHighResolutionCapable=True,
                     NSPrincipalClass="NSApplication", NSDisableAutomaticTermination=True)
        (folder / "Info.plist").write_bytes(plistlib.dumps(plist))
        run("go", "run", "icon.go", resources / "AppIcon.icns")
        for arch in ("arm64", "amd64"):
            env = dict(os.environ, GOOS="darwin", GOARCH=arch, CGO_ENABLED="1",
                       MACOSX_DEPLOYMENT_TARGET="13.0",
                       CGO_LDFLAGS="-framework UniformTypeIdentifiers -mmacosx-version-min=13.0",
                       CGO_CFLAGS="-O2 -mmacosx-version-min=13.0 -Wno-deprecated-declarations")
            run("go", "build", "-trimpath", "-buildvcs=false", "-tags", "desktop,production",
                "-ldflags=-s -w -buildid=", "-o", root / arch, ".", env=env)
        run("lipo", "-create", root / "arm64", root / "amd64", "-output", binary)
        (resources / "LICENSES.txt").write_text(notices("darwin"), encoding="utf-8")
        run("plutil", "-lint", folder / "Info.plist")
        run("codesign", "--force", "--sign", "-", "--timestamp=none", app)
        run("codesign", "--verify", "--strict", "--deep", app)
        run("ditto", "-c", "-k", "--keepParent", "--norsrc", app, out / "MRR-Manager-macOS.zip")
        run("ditto", app, out / app.name)
        run("codesign", "--verify", "--strict", "--deep", out / app.name)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=HERE / "build")
    build(parser.parse_args().output.resolve())
