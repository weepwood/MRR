"""Run the source-tree invariants once, independent of the selected test suites."""
from pathlib import Path

from scripts.check_architecture_boundaries import violations
from scripts.check_engineering_docs import validate
from scripts.engineering_preflight import configuration_problems


def main() -> int:
    root = Path(__file__).resolve().parents[1]
    problems = validate(root) + configuration_problems(root) + violations(root)
    for problem in problems:
        print(problem)
    return int(bool(problems))


if __name__ == "__main__":
    raise SystemExit(main())
