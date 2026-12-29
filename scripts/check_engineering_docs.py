"""Check maintained onboarding instructions against repository source-of-truth files."""
from pathlib import Path
import json
import re
import xml.etree.ElementTree as ET


LOCAL_LINK = re.compile(r"\]\(([^)#\s]+)(?:#[^)]*)?\)")


def skill_problems(path: Path, text: str, routes: set[Path]) -> list[str]:
    # MRR stores identity and description as top-level, single-line YAML scalars.
    header = re.match(r"\A---\n(.*?)\n---(?:\n|$)", text, re.S)
    if not header:
        return ["missing skill frontmatter"]
    problems = []
    for field in ("name", "description"):
        values = re.findall(rf"^{field}:[ \t]*(.*)$", header[1], re.M)
        value = values[0].strip() if len(values) == 1 else ""
        if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
            value = value[1:-1].strip()
        if not value or value.startswith("#") or value in {"~", "null", "|", ">"}:
            problems.append(f"missing or duplicate skill {field}")
        elif field == "name" and (value != path.parent.name or len(value) > 64
                                  or not re.fullmatch("[a-z0-9]+(?:-[a-z0-9]+)*", value)):
            problems.append("skill name must match its kebab-case directory")
    if path.resolve() not in routes:
        problems.append("unlisted skill in docs/product/AI-DEVELOPMENT.md")
    return problems


def validate(root: Path) -> list[str]:
    problems: list[str] = []
    version = (root / "VERSION").read_text(encoding="utf-8").strip()
    readme = (root / "README.md").read_text(encoding="utf-8")
    package = root / "frontend-fantastic-admin/package.json"
    if package.exists():
        node = json.loads(package.read_text(encoding="utf-8"))["engines"]["node"]
        if node not in readme:
            problems.append("README.md: Node requirement differs from package.json")
    for value in re.findall(r"当前值为 \*\*([^*]+)\*\*", readme):
        if value != version:
            problems.append("README.md: product version differs from VERSION")
    for note in re.findall(r"\]\(release-notes/([^/)]+)\.md\)", readme.split("\n## ", 1)[0]):
        if note != version:
            problems.append(f"README.md: release note {note} differs from VERSION")
    # Both hand-written summaries ship with the candidate, before a release date exists.
    heading = re.compile(r"^#{2,3} +\[?" + re.escape(version) + r"(?=\]|\s|$)", re.M)
    for relative in ("CHANGELOG.md", "vitepress-doc/user-guide/release-notes.md"):
        path = root / relative
        if not path.is_file():
            problems.append(f"{relative}: missing release summary")
        elif not heading.search(path.read_text(encoding="utf-8")):
            problems.append(f"{relative}: missing heading for VERSION {version}")
    pom = root / "backend-repo/pom.xml"
    if pom.exists():
        ns = {"m": "http://maven.apache.org/POM/4.0.0"}
        boot = ET.parse(pom).findtext("m:parent/m:version", namespaces=ns)
        for value in re.findall(r"Spring Boot ([\d.]+)", readme):
            if value != boot:
                problems.append("README.md: Spring Boot version differs from pom.xml")
    for relative in ("frontend-fantastic-admin/ENGINEERING.md", "backend-repo/ENGINEERING_GUIDE.md"):
        path = root / relative
        if path.exists() and re.search(
            r"git (?:checkout|switch) (?:(?:dev|develop)\b|(?:-b|-c) \S+ origin/main\b)",
            path.read_text(encoding="utf-8"),
        ):
            problems.append(f"{relative}: outdated local branch instructions")
    # Check navigation only in maintained entry points. Historical records may reference old paths.
    skills = sorted((root / ".agents/skills").glob("*/SKILL.md"))
    entries = (
        "README.md", "CONTRIBUTING.md", "DESIGN.md", "CHANGELOG.md",
        "AGENTS.md", "CLAUDE.md", "ARCHITECTURE.md", "ROADMAP.md", "docs/README.md",
        "frontend-fantastic-admin/ENGINEERING.md", "backend-repo/ENGINEERING_GUIDE.md",
        "docs/engineering/ai-assisted-development-governance.md", "docs/product/AI-DEVELOPMENT.md", "docs/engineering/ai-handoff.md",
    )
    index = root / "docs/product/AI-DEVELOPMENT.md"
    routes = set()
    if index.is_file():
        routes = {(index.parent / link).resolve()
                  for link in LOCAL_LINK.findall(index.read_text(encoding="utf-8"))
                  if link.endswith("/SKILL.md") and not re.match(r"[a-zA-Z][\w+.-]*:", link)}
    for path in [root / name for name in entries] + skills:
        if not path.is_file():
            continue
        relative = path.relative_to(root)
        content = path.read_text(encoding="utf-8")
        if path in skills:
            problems.extend(f"{relative}: {problem}" for problem in skill_problems(path, content, routes))
            for frozen in ("docs/product/ROADMAP.md", "docs/backend/ROADMAP.md"):
                if frozen in content:
                    problems.append(f"{relative}: frozen task list {frozen}")
        for link in LOCAL_LINK.findall(content):
            if re.match(r"[a-zA-Z][\w+.-]*:", link):
                continue
            target = (path.parent / link).resolve()
            if not target.is_relative_to(root.resolve()) or not target.exists():
                problems.append(f"{relative}: invalid local link {link}")
    wrapper = root / 'backend-repo/.mvn/wrapper/maven-wrapper.properties'
    if wrapper.exists():
        match = re.search(r'/apache-maven/([\d.]+)/', wrapper.read_text(encoding='utf-8'))
        if not match:
            problems.append('Maven Wrapper distribution version is missing')
        else:
            for relative in ('README.md', 'backend-repo/ENGINEERING_GUIDE.md'):
                text = (root / relative).read_text(encoding='utf-8')
                for version in re.findall(r'Maven (?:Wrapper，固定 Maven |Wrapper )([\d.]+)', text):
                    if version != match[1]:
                        problems.append(f'{relative}: Maven version differs from Wrapper')
    return problems


if __name__ == "__main__":
    findings = validate(Path(__file__).resolve().parents[1])
    print("\n".join(findings) if findings else "Engineering documentation consistent.")
    raise SystemExit(bool(findings))
