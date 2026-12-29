"""Opt-in paths for local builds and disposable test clusters."""
from __future__ import annotations

import os
from pathlib import Path
import re


def _root() -> Path | None:
    raw = os.environ.get("MRR_CACHE_ROOT")
    if not raw or os.name != "posix":
        return None
    # Maven options and pg_ctl command strings must contain a single literal path.
    if not re.fullmatch(r"/[A-Za-z0-9_./-]+", raw) or ".." in Path(raw).parts:
        raise ValueError("MRR_CACHE_ROOT must be a simple absolute POSIX path")
    root = Path(raw).resolve(strict=True)
    if (root == Path("/") or not re.fullmatch(r"/[A-Za-z0-9_./-]+", str(root))
            or not (root / "tmp").is_dir() or (root / "tmp").is_symlink()):
        raise ValueError("MRR_CACHE_ROOT requires a dedicated tmp directory")
    return root


def postgres_temp_parent() -> Path:
    root = _root()
    if root is None:
        return Path("/tmp")
    parent = root / "tmp"
    # Keep the longest rehearsal socket within macOS's 104-byte sun_path.
    sample = parent / "mrr-ha-compensation-XXXXXXXX/restore-fresh-sock/.s.PGSQL.65535"
    if len(os.fsencode(sample)) >= 104:
        raise ValueError("MRR_CACHE_ROOT is too long for PostgreSQL sockets")
    return parent


def cache_environment() -> dict[str, str]:
    """Rebuild fixed options. Never pass through arbitrary JVM or npm flags."""
    root = _root()
    if root is None:
        return {}
    tmp = str(root / "tmp")
    env = {
        "MRR_CACHE_ROOT": str(root), "TMPDIR": tmp, "TMP": tmp, "TEMP": tmp,
        "JDK_JAVA_OPTIONS": f"-Djava.io.tmpdir={tmp}",
        "MAVEN_USER_HOME": str(root / "maven"),
        "MAVEN_OPTS": f"-Dmaven.repo.local={root}/maven/repository",
        "XDG_CACHE_HOME": str(root / "xdg"),
        "PYTHONPYCACHEPREFIX": str(root / "python"),
        "NODE_COMPILE_CACHE": str(root / "node"),
        "COREPACK_HOME": str(root / "corepack"),
        "npm_config_cache": str(root / "npm"),
        "PLAYWRIGHT_BROWSERS_PATH": str(root / "playwright"),
    }
    # pnpm 10 (pinned by the frontend) and the pnpm 11 launcher use different prefixes.
    for prefix in ("npm_config_", "pnpm_config_"):
        for name in ("store", "cache", "state"):
            env[f"{prefix}{name}_dir"] = str(root / "pnpm" / name)
    return env
