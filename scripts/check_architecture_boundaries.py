"""Ratchet existing direct imports without introducing a new architecture framework."""
import json
from pathlib import Path
import re

IMPORT = re.compile(r"""\b(?:from\s*|import\s*(?P<dynamic>\(\s*)?)(?P<quote>["'`])(?P<target>(?:@/|\.{1,2}/)[^"'`]+)(?P=quote)""")
ROOT = Path(__file__).resolve().parents[1]
CONTROLLERS = "backend-repo/src/main/java/com/weepwood/imgapi/controller"


def violations(root: Path, legacy: dict[str, set[str]] | None = None) -> list[str]:
    legacy = {} if legacy is None else legacy
    problems = []
    observed = {}
    mapper_types = {file.stem for file in (root / "backend-repo/src/main/java/com/weepwood/imgapi/mapper").glob("*.java")}
    for file in (root / CONTROLLERS).rglob("*.java"):
        source = re.sub(r"/\*.*?\*/|//[^\n]*", "", file.read_text(encoding="utf-8"), flags=re.S)
        # Count concrete types used under wildcard imports, including fields,
        # constructor arguments and nested return types; import count is insufficient.
        edges = set(re.findall(r"\bcom\.weepwood\.imgapi\.mapper\.([\w*]+)", source))
        if "*" in edges:
            # Match repository Mapper types, not unrelated Jackson ObjectMapper.
            edges.update(set(re.findall(r"\b[A-Z][A-Za-z0-9_]*\b", source)) & mapper_types)
        edges.update(re.findall(r"\bcom\.weepwood\.imgapi\.(repository\.[\w*]+(?:\.[\w*]+)*)", source))
        edges.update(re.findall(r"\b(?:org\.springframework\.jdbc|javax\.sql)\.[\w.*]+", source))
        edges.update(re.findall(r"\bjava\.sql\.(?:Connection|DriverManager|\w*Statement|ResultSet|\*)", source))
        path = file.relative_to(root).as_posix()
        observed[path] = edges
        if edges - legacy.get(path, set()):
            problems.append(f"{path}: controller must use a service for data access")
    for path, allowed in legacy.items():
        if allowed - observed.get(path, set()):
            problems.append(f"{path}: stale legacy allowance; reduce/remove it")
    return problems + frontend_violations(root)


def frontend_violations(root: Path) -> list[str]:
    src = (root / "frontend-fantastic-admin/src").resolve()
    baseline = root / "quality/frontend-page-imports.json"
    entries = json.loads(baseline.read_text(encoding="utf-8")) if baseline.exists() else {}
    allowed = {(caller, target) for caller, targets in entries.items() for target in targets}
    observed = set()
    problems = []
    shared = {"ui", "components", "api", "store", "utils", "composables"}
    checked = shared | {"features", "views", "App.vue", "main.ts", "layouts", "router"}
    for file in src.rglob("*"):
        if file.suffix not in {".ts", ".vue", ".tsx", ".js", ".jsx"}:
            continue
        relative = file.relative_to(src)
        layer = relative.parts[0]
        if layer != "ui" and ("__tests__" in relative.parts or file.stem.endswith((".test", ".spec"))):
            continue
        if layer not in checked:
            continue
        caller = relative.as_posix()
        for match in IMPORT.finditer(file.read_text(encoding="utf-8")):
            target = match["target"].split("?", 1)[0]
            path = (src / target[2:] if target.startswith("@/") else file.parent / target).resolve()
            if not path.is_relative_to(src):
                continue
            dest = path.relative_to(src)
            if not dest.parts:
                continue
            dependency = dest.parts[0]
            if layer == "ui" and dependency in {"api", "store"}:
                problems.append(f"{caller}: shared UI imports business layer ({target})")
            elif layer in shared and dependency in {"views", "features"}:
                problems.append(f"{caller}: {layer} imports {dependency} ({target})")
            elif layer == "features" and (dependency in {"views", "layouts", "router", "App.vue", "main.ts"}
                                          or dependency == "features" and relative.parts[:2] != dest.parts[:2]):
                problems.append(f"{caller}: invalid feature dependency ({target})")
            elif dependency == "views":
                if layer == "views" and relative.parts[:2] == dest.parts[:2]:
                    continue
                if caller in {"router/routes.ts", "router/index.ts"} and match["dynamic"] and path.suffix == ".vue":
                    continue
                observed.add((caller, dest.as_posix()))
    for caller, target in sorted(observed & allowed):
        path = src / target
        candidates = [path]
        if not path.suffix:
            for suffix in (".ts", ".tsx", ".js", ".jsx", ".vue"):
                candidates.extend((path.with_suffix(suffix), path / ("index" + suffix)))
        if not any(candidate.is_file() for candidate in candidates):
            problems.append(f"{caller}: missing page import target ({target})")
    for caller, target in sorted(observed - allowed):
        problems.append(f"{caller}: unexpected page import ({target})")
    for caller, target in sorted(allowed - observed):
        problems.append(f"{caller}: stale page import allowance ({target})")
    return problems


if __name__ == "__main__":
    problems = violations(ROOT)
    for problem in problems:
        print(problem)
    raise SystemExit(bool(problems))
