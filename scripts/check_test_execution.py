"""Reject missing, skipped or failed PostgreSQL integration test reports."""
import argparse
from collections import defaultdict
import math
from pathlib import Path
import xml.etree.ElementTree as ET


def fork_summary(fork_times: dict[str, list[float]]) -> list[str]:
    if len(fork_times) < 2:
        return []
    loads = [sum(fork_times[port]) for port in sorted(fork_times)]
    return [
        "PostgreSQL suite totals per fork: " + ", ".join(f"{load:.2f}s" for load in loads),
        f"PostgreSQL longest minus shortest fork: {max(loads) - min(loads):.2f}s",
    ]


def validate(reports: Path, expected: set[str] | None = None, *, isolated_forks=False, fork_count: int = 2,
             local_fork_ports: tuple[int, ...] | None = None) -> list[str]:
    problems: list[str] = []
    if expected is not None and not expected:
        problems.append("No PostgreSQL test sources found")
    seen: set[str] = set()
    cases: set[tuple[str, str]] = set()
    ports = set()
    timings = []
    fork_times = defaultdict(list)
    for path in reports.glob("TEST-*.xml"):
        try:
            suite = ET.parse(path).getroot()
            name = suite.get("name", "").rsplit(".", 1)[-1]
            if not name.endswith("PostgresqlIT") and name not in (expected or set()):
                continue
            if name in seen:
                problems.append(f"{name}: duplicate report")
            seen.add(name)
            seconds = float(suite.get("time", "0"))
            if not math.isfinite(seconds) or seconds < 0:
                raise ValueError("invalid duration")
            timings.append((seconds, name))
            prop = suite.find("./properties/property[@name='mrr.ci.port']")
            port = prop.get("value") if prop is not None else None
            if port:
                fork_times[port].append(seconds)
            if isolated_forks or local_fork_ports is not None:
                ports.add(port)
            if int(suite.get("tests", "0")) <= 0:
                problems.append(f"{name}: no executed tests")
            tests = suite.findall("testcase")
            if int(suite.get("tests", "0")) != len(tests):
                problems.append(f"{name}: test count mismatch")
            for case in tests:
                key = (case.get("classname", ""), case.get("name", ""))
                if not all(key) or key[0] != suite.get("name"):
                    problems.append(f"{name}: missing or mismatched test identity")
                if key in cases:
                    problems.append(f"{name}: duplicate test execution")
                cases.add(key)
                if any(case.find(tag) is not None for tag in ("skipped", "failure", "error")):
                    problems.append(f"{name}: unsuccessful test case")
            for counter in ("skipped", "failures", "errors"):
                if int(suite.get(counter, "0")):
                    problems.append(f"{name}: {counter} must be zero")
        except (ET.ParseError, ValueError):
            problems.append(f"{path.name}: invalid test report")
    if isolated_forks:
        if fork_count not in (2, 3, 4) or ports != {f"543{n}" for n in range(1, fork_count + 1)}:
            problems.append("Expected reports from all assigned PostgreSQL services")
    if local_fork_ports is not None:
        expected_ports = {str(port) for port in local_fork_ports}
        if len(expected_ports) not in (2, 3, 4) or len(expected_ports) != len(local_fork_ports) or ports != expected_ports:
            problems.append("Expected reports from all private local PostgreSQL services")
    if __name__ == "__main__":
        # Suite sums expose scheduling drift. They exclude fork startup and are not wall time.
        for line in fork_summary(fork_times):
            print(line)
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
                        "backend-repo/src/test/java")
    parser.add_argument("--isolated-forks", action="store_true")
    parser.add_argument("--fork-count", type=int, choices=(2, 3, 4))
    args = parser.parse_args()
    if args.fork_count and not args.isolated_forks:
        parser.error("--fork-count requires --isolated-forks")
    expected = {path.stem for path in args.source.rglob("*IT.java")}
    findings = validate(args.reports, expected, isolated_forks=args.isolated_forks, fork_count=args.fork_count or 2)
    print("\n".join(findings) if findings else f"All {len(expected)} PostgreSQL test classes executed without skips.")
    raise SystemExit(bool(findings))
