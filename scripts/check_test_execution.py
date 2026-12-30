"""Reject missing, skipped or failed PostgreSQL integration test reports."""
import argparse
from pathlib import Path
import xml.etree.ElementTree as ET


def validate(reports: Path, expected: set[str] | None = None, *, isolated_forks=False,
             local_fork_ports: tuple[int, int] | None = None) -> list[str]:
    problems: list[str] = []
    seen: set[str] = set()
    ports = set()
    timings = []
    for path in reports.glob("TEST-*.xml"):
        try:
            suite = ET.parse(path).getroot()
            name = suite.get("name", "").rsplit(".", 1)[-1]
            if not name.endswith("PostgresqlIT") and name not in (expected or set()):
                continue
            seen.add(name)
            timings.append((float(suite.get("time", "0")), name))
            if isolated_forks or local_fork_ports is not None:
                prop = suite.find("./properties/property[@name='mrr.ci.port']")
                ports.add(prop.get("value") if prop is not None else None)
            if int(suite.get("tests", "0")) <= 0:
                problems.append(f"{name}: no executed tests")
            for counter in ("skipped", "failures", "errors"):
                if int(suite.get(counter, "0")):
                    problems.append(f"{name}: {counter} must be zero")
        except (ET.ParseError, ValueError):
            problems.append(f"{path.name}: invalid test report")
    if isolated_forks and ports != {"5431", "5432"}:
        problems.append("Expected reports from both isolated PostgreSQL services")
    if local_fork_ports is not None:
        expected_ports = {str(port) for port in local_fork_ports}
        if len(expected_ports) != 2 or ports != expected_ports:
            problems.append("Expected reports from both private local PostgreSQL services")
    if __name__ == "__main__":
        for seconds, name in sorted(timings, reverse=True)[:8]:
            print(f"PostgreSQL {seconds:.1f}s {name}")
    if not seen:
        problems.append("No PostgreSQL integration test reports found")
    for name in sorted((expected or set()) - seen):
        problems.append(f"{name}: missing report")
    return problems


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reports", type=Path, required=True)
    parser.add_argument("--source", type=Path, default=Path(__file__).resolve().parents[1] /
                        "backend-repo/src/test/java/com/zjcxph/imgapi/integration")
    parser.add_argument("--isolated-forks", action="store_true")
    args = parser.parse_args()
    expected = {path.stem for path in args.source.rglob("*PostgresqlIT.java")}
    findings = validate(args.reports, expected, isolated_forks=args.isolated_forks)
    print("\n".join(findings) if findings else f"All {len(expected)} PostgreSQL test classes executed without skips.")
    raise SystemExit(bool(findings))
