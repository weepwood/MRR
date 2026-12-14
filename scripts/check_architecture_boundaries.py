"""Ratchet existing direct imports without introducing a new architecture framework."""
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
CONTROLLERS = "backend-repo/src/main/java/com/zjcxph/imgapi/controller"


def violations(root: Path, legacy: dict[str, set[str]] | None = None) -> list[str]:
    legacy = {} if legacy is None else legacy
    problems = []
    observed = {}
    mapper_types = {file.stem for file in (root / "backend-repo/src/main/java/com/zjcxph/imgapi/mapper").glob("*.java")}
    for file in (root / CONTROLLERS).rglob("*.java"):
        source = re.sub(r"/\*.*?\*/|//[^\n]*", "", file.read_text(encoding="utf-8"), flags=re.S)
        # Count concrete types used under wildcard imports, including fields,
        # constructor arguments and nested return types; import count is insufficient.
        edges = set(re.findall(r"\bcom\.zjcxph\.imgapi\.mapper\.([\w*]+)", source))
        if "*" in edges:
            # Match repository Mapper types, not unrelated Jackson ObjectMapper.
            edges.update(set(re.findall(r"\b[A-Z][A-Za-z0-9_]*\b", source)) & mapper_types)
        edges.update(re.findall(r"\bcom\.zjcxph\.imgapi\.(repository\.[\w*]+(?:\.[\w*]+)*)", source))
        edges.update(re.findall(r"\b(?:org\.springframework\.jdbc|javax\.sql)\.[\w.*]+", source))
        edges.update(re.findall(r"\bjava\.sql\.(?:Connection|DriverManager|\w*Statement|ResultSet|\*)", source))
        path = file.relative_to(root).as_posix()
        observed[path] = edges
        if edges - legacy.get(path, set()):
            problems.append(f"{path}: controller must use a service for data access")
    for path, allowed in legacy.items():
        if allowed - observed.get(path, set()):
            problems.append(f"{path}: stale legacy allowance; reduce/remove it")
    frontend = root / "frontend-fantastic-admin/src"
    for layer in ("ui", "components", "api", "store", "utils"):
        forbidden = ("views", "api", "store") if layer == "ui" else ("views",)
        roots = tuple((frontend / name).resolve() for name in forbidden)
        for file in (frontend / layer).rglob("*"):
            if file.suffix not in {".ts", ".vue", ".tsx", ".js", ".jsx"}:
                continue
            if layer != "ui" and ("__tests__" in file.parts or file.stem.endswith((".test", ".spec"))):
                continue
            for target in re.findall(r'''(?:from\s*|import\s*(?:\(\s*)?)["']([^"']+)["']''', file.read_text(encoding="utf-8")):
                if layer != "ui" and not target.startswith(("@/", "./", "../")):
                    continue
                resolved = (frontend / target[2:] if target.startswith("@/") else file.parent / target).resolve()
                if any(resolved.is_relative_to(path) for path in roots):
                    reason = "shared UI imports business layer" if layer == "ui" else f"{layer} imports a page"
                    problems.append(f"{file.relative_to(root).as_posix()}: {reason} ({target})")
    return problems


if __name__ == "__main__":
    problems = violations(ROOT)
    for problem in problems:
        print(problem)
    raise SystemExit(bool(problems))
