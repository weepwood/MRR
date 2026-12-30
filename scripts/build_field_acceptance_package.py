#!/usr/bin/env python3
"""Build a redacted field-acceptance execution package.

The package contains scripts, runbooks and blank evidence templates. It never
copies application secrets, database dumps, patient data, build artifacts or
local test logs. A manifest with SHA-256 values makes the package auditable
before it is copied to an approved Windows or HIS integration host.
"""

from __future__ import annotations

import argparse
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
import shutil
import subprocess
import zipfile

ROOT = Path(__file__).resolve().parents[1]
DEFAULT_NAME = "MRR-第四阶段现场验收执行包-20261231"
PACKAGE_FILES = {
    "scripts/his_integration_probe.py": "scripts/his_integration_probe.py",
    "scripts/windows-server2022-acceptance.ps1": "scripts/windows-server2022-acceptance.ps1",
    "scripts/windows-printer-acceptance.ps1": "scripts/windows-printer-acceptance.ps1",
    "scripts/local_backend_verify.py": "scripts/local_backend_verify.py",
    "fixtures/mrr-printer-synthetic.txt": "fixtures/mrr-printer-synthetic.txt",
    "docs/engineering/archive-stage4-field-acceptance-20261231.md": "docs/archive-stage4-field-acceptance-20261231.md",
    "docs/engineering/archive-stage3-preacceptance-20261231.md": "docs/archive-stage3-preacceptance-20261231.md",
    "docs/engineering/hospital-replica-acceptance-record.md": "docs/hospital-replica-acceptance-record.md",
    "backend-repo/docs/his-external-archive-integration-guide.md": "docs/his-external-archive-integration-guide.md",
    "backend-repo/examples/his-integration/README.md": "docs/his-integration-examples.md",
}


def sha256(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def git_sha() -> str:
    try:
        return subprocess.check_output(
            ["git", "rev-parse", "HEAD"], cwd=ROOT, text=True, stderr=subprocess.DEVNULL
        ).strip()
    except (OSError, subprocess.CalledProcessError):
        return "unknown"


def package_readme() -> str:
    return """# MRR 第四阶段现场验收执行包

本包只包含可审计脚本、协议说明和空白取证模板。执行前先核对 `MANIFEST.json` 的 SHA-256，确认版本和目标环境，再将本包复制到获准的 HIS 联调主机或 Windows Server 2022 验收目录。

## 执行顺序

1. 在隔离副本填写 `docs/hospital-replica-acceptance-record.md`，记录版本、Git SHA、制品摘要、数据范围和负责人。
2. 在 Windows Server 2022 本机以管理员 PowerShell 执行 `scripts/windows-server2022-acceptance.ps1`。脚本只读检查操作系统、服务、磁盘和可选入口状态，不会安装、启动、停止或迁移。
3. 在 HIS 后端或获准的联调主机设置 `MRR_HIS_BASE_URL`、`MRR_HIS_CLIENT_ID`、`MRR_HIS_HMAC_SECRET`、`MRR_HIS_EXTERNAL_USER_ID`、`MRR_HIS_BAH` 和可选的 `MRR_HIS_SJH`，运行 `scripts/his_integration_probe.py --evidence his-probe.json`。Secret 不进入命令行和报告。
4. 现场负责人明确指定打印机后先执行队列盘点。只有在批准的测试窗口才加 `-SendTestPage`，随后人工核对纸张、顺序、病案标识和照片或签收证据。队列提交本身不能写成实际出纸通过。
5. 将 JSON、截图、请求号和签字记录留在院内受控目录。不要把病案、票据、Cookie、Secret、原始日志或数据库备份放入本包或 Git。

## 退出码

- `0` 表示脚本完成且该脚本定义的检查通过。
- `1` 表示检查失败。
- `2` 表示现场材料缺失、环境不符或需要人工确认，不能记录为 PASS。

真实 HIS、Windows Server 2022 和实体打印机没有在本机代验。任何缺少现场证据的项目保持 `PENDING` 或 `BLOCKED`。
"""


def build(output_root: Path) -> tuple[Path, Path]:
    package_dir = output_root / DEFAULT_NAME
    if package_dir.exists():
        shutil.rmtree(package_dir)
    package_dir.mkdir(parents=True)
    copied: list[dict[str, object]] = []
    for source_name, target_name in PACKAGE_FILES.items():
        source = ROOT / source_name
        if not source.is_file():
            raise FileNotFoundError(source)
        target = package_dir / target_name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(source, target)
        copied.append({"path": target_name, "bytes": target.stat().st_size, "sha256": sha256(target)})

    (package_dir / "README.md").write_text(package_readme(), encoding="utf-8")
    copied.append({"path": "README.md", "bytes": (package_dir / "README.md").stat().st_size, "sha256": sha256(package_dir / "README.md")})
    manifest = {
        "schema": "mrr-field-acceptance-package/v1",
        "createdAt": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "sourceGitSha": git_sha(),
        "secretPolicy": "No secrets, tokens, cookies, patient data, database dumps or local logs are included.",
        "files": sorted(copied, key=lambda item: str(item["path"])),
    }
    (package_dir / "MANIFEST.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    archive = output_root / f"{DEFAULT_NAME}.zip"
    if archive.exists():
        archive.unlink()
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED) as bundle:
        for path in sorted(package_dir.rglob("*")):
            if path.is_file():
                bundle.write(path, path.relative_to(output_root))
    return package_dir, archive


def main() -> int:
    parser = argparse.ArgumentParser(description="生成 MRR 第四阶段现场验收执行包")
    parser.add_argument("--output", type=Path, default=ROOT / "outputs", help="输出目录")
    args = parser.parse_args()
    directory, archive = build(args.output.resolve())
    print(json.dumps({"directory": str(directory), "archive": str(archive)}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
