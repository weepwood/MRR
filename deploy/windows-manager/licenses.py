"""Collect notices for modules linked into the selected desktop binary."""
import os
from pathlib import Path
import subprocess
import sys
import zipfile

HERE = Path(__file__).resolve().parent


def notices(target):
    env = dict(os.environ, GOOS=target, GOARCH="amd64", CGO_ENABLED="1" if target == "darwin" else "0")
    modules = subprocess.check_output(
        ["go", "list", "-tags", "desktop,production,wv2runtime.error", "-deps", "-f",
         "{{if .Module}}{{.Module.Path}}|{{.Module.Dir}}{{end}}", "."], cwd=HERE, env=env, text=True
    )
    go = Path(subprocess.check_output(["go", "env", "GOROOT"], cwd=HERE, text=True).strip())
    result = ["Go\n" + (go / "LICENSE").read_text(encoding="utf-8")]
    paths = {name: HERE / "node_modules" / name for name in ("vue", "lucide-vue-next")}
    for info in sorted(set(modules.splitlines()) - {""}):
        mod, directory = info.split("|", 1)
        if mod != "mrr.local/manager":
            paths[mod] = Path(directory) if directory else HERE / "vendor" / mod
    for name, path in paths.items():
        found = False
        for file in sorted(path.iterdir()):
            if file.is_file() and file.name.lower().split(".")[0] in ("license", "licence", "copying", "patents", "notice"):
                result.append(name + "\n" + file.read_text(encoding="utf-8", errors="replace"))
                found = True
        if not found:
            raise RuntimeError("Missing license for " + name)
    if target == "windows":
        with zipfile.ZipFile(HERE / "build/pg16.zip") as runtime:
            for name in ("server_license.txt", "commandlinetools_3rd_party_licenses.txt"):
                result.append("PostgreSQL 16.16 · " + name + "\n" + runtime.read(name).decode("utf-8", errors="replace"))
        result.append("Microsoft Edge WebView2 Runtime (Evergreen Standalone Installer x64)\n"
                      "Copyright Microsoft Corporation. Distributed as an unmodified installer.\n"
                      "https://developer.microsoft.com/microsoft-edge/webview2/")
    return "\n\n".join(result)


if __name__ == "__main__":
    Path(sys.argv[1]).write_text(notices("windows"), encoding="utf-8")
