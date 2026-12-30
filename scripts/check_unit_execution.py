"""Check full Surefire executions, including @Nested cases discovered by their enclosing class."""
import argparse
from pathlib import Path
import xml.etree.ElementTree as ET


def validate_units(reports: Path, source: Path) -> list[str]:
    expected = {
        ".".join(path.relative_to(source).with_suffix("").parts)
        for path in source.rglob("*.java")
        if path.stem.endswith(("Test", "Tests", "TestCase")) and "integration" not in path.relative_to(source).parts
    }
    problems = []
    executed = set()
    cases = set()
    for path in reports.glob("TEST-*.xml"):
        try:
            suite = ET.parse(path).getroot()
            tests = suite.findall("testcase")
            if int(suite.attrib["tests"]) != len(tests):
                problems.append(f"{path.name}: test count mismatch")
            if any(int(suite.attrib[key]) != 0 for key in ("skipped", "errors", "failures")):
                problems.append(f"{path.name}: skipped or unsuccessful tests")
            for case in tests:
                name = case.attrib["classname"]
                key = name, case.attrib["name"]
                if key in cases:
                    problems.append(f"{name}: duplicate test execution")
                cases.add(key)
                if any(case.find(tag) is not None for tag in ("skipped", "failure", "error")):
                    problems.append(f"{name}: unsuccessful test case")
                    continue
                executed.add(name.split("$", 1)[0])
        except (ET.ParseError, ValueError, KeyError):
            problems.append(f"{path.name}: invalid test report")
    if not expected or not cases:
        problems.append("Missing unit test sources or reports")
    problems.extend(f"{name}: missing test execution" for name in sorted(expected - executed))
    return problems


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reports", type=Path, required=True)
    args = parser.parse_args()
    findings = validate_units(args.reports, Path(__file__).resolve().parents[1] / "backend-repo/src/test/java")
    print("\n".join(findings) if findings else "Surefire tests complete without skips or duplicates.")
    raise SystemExit(bool(findings))
