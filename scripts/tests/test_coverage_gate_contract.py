import json
import os
import shutil
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import unittest
import xml.etree.ElementTree as ET

from scripts.ci_build_scope import needs_release_build
from scripts.coverage_floor import LINE_FLOORS, require_line_floor
from scripts.jacoco_coverage import COUNTER_ORDER
from scripts.vitest_coverage import METRIC_ORDER


ROOT = Path(__file__).resolve().parents[2]


class CoverageGateContractTest(unittest.TestCase):
    def test_manual_coverage_consumer_finds_both_actual_artifact_directory_layouts(self):
        workflow = (ROOT / '.github/workflows/coverage-baseline.yml').read_text(encoding='utf-8')
        command = re.search(r'xml_path="\$\((.*?)\)"', workflow).group(1)
        bash = (Path(shutil.which('git')).parent.parent / 'bin/bash.exe'
                if os.name == 'nt' else Path(shutil.which('bash')))
        for layout in ('artifacts/integration/site/jacoco/jacoco.xml',
                       'artifacts/integration/jacoco/jacoco.xml'):
            with self.subTest(layout=layout), tempfile.TemporaryDirectory() as directory:
                report = Path(directory) / layout
                report.parent.mkdir(parents=True)
                report.write_text('<report name="synthetic"/>', encoding='utf-8')
                found = subprocess.check_output([str(bash), '-c', command], cwd=directory, text=True).strip()
                self.assertEqual(layout, found)

    def test_verify_generates_combined_report(self):
        ns = {"m": "http://maven.apache.org/POM/4.0.0"}
        tree = ET.parse(ROOT / "backend-repo/pom.xml")
        reports = tree.findall(".//m:plugin[m:artifactId='jacoco-maven-plugin']/m:executions/m:execution", ns)
        self.assertTrue(any(e.findtext("m:phase", namespaces=ns) == "verify" for e in reports))

    def test_critical_database_tests_cannot_silently_skip_for_missing_docker(self):
        for path in (ROOT / "backend-repo/src/test/java/com/weepwood/imgapi/integration").rglob("*PostgresqlIT.java"):
            self.assertNotIn("disabledWithoutDocker", path.read_text(encoding="utf-8"), str(path))

    def test_full_coverage_comparison_is_required_before_release(self):
        workflow = (ROOT / ".github/workflows/windows-release-package.yml").read_text(encoding="utf-8")
        self.assertIn("run: bash scripts/ci_verify_application.sh", workflow)
        workflow = (ROOT / "scripts/ci_verify_application.sh").read_text()
        self.assertGreaterEqual(workflow.count("--fail-on-regression"), 3)
        self.assertIn("scripts/check_test_execution.py", workflow)
        release = (ROOT / ".github/workflows/release-on-version-bump.yml").read_text(encoding="utf-8")
        self.assertIn("needs: [identity, qualify]", release)
        self.assertIn("./.github/workflows/release-validation.yml", release)

    def test_full_dry_run_retention_does_not_grant_publication(self):
        release = (ROOT / ".github/workflows/release-on-version-bump.yml").read_text(encoding="utf-8")
        dispatch = release.split("permissions:", 1)[0]
        self.assertIn("retain_candidate:", dispatch)
        self.assertRegex(dispatch, r"retain_candidate:[\s\S]*?type: boolean[\s\S]*?default: false")
        self.assertIn("retain_candidate: ${{ !inputs.dry_run || inputs.retain_candidate }}", release)
        self.assertIn("if: inputs.dry_run == false && github.ref == 'refs/heads/main'", release)
        self.assertIn("needs: [identity, qualify]", release)
        validation = (ROOT / ".github/workflows/release-validation.yml").read_text(encoding="utf-8")
        self.assertIn("candidate_complete: ${{ inputs.retain_candidate }}", validation)
        self.assertIn("retain_candidate: ${{ inputs.retain_candidate }}", validation)
        self.assertIn('test "${BUILD}" = success && test "${RECOVERY}" = success', validation)


class LineFloorTest(unittest.TestCase):
    def test_unit_floor_and_strict_goals_survive_rounding(self):
        self.assertEqual((16763, 23686), LINE_FLOORS["backend-unit"])
        self.assertEqual((21347, 23686), LINE_FLOORS["backend-combined"])
        self.assertEqual((18565, 30866), LINE_FLOORS["frontend"])
        for scope, percent in (("backend-combined", 90), ("frontend", 60)):
            with self.subTest(scope=scope):
                minimum, total = LINE_FLOORS[scope]
                self.assertGreater(minimum * 100, total * percent)
                with self.assertRaises(ValueError):
                    require_line_floor(scope, percent, 100)
                require_line_floor(scope, minimum, total)

    def test_exact_ratios_and_invalid_counts(self):
        for scope, (covered, total) in LINE_FLOORS.items():
            with self.subTest(scope=scope):
                require_line_floor(scope, covered * 2, total * 2)
                require_line_floor(scope, covered + 1, total)
                for values in [(covered - 1, total), (0, 0), (-1, 20), (21, 20)]:
                    with self.assertRaises(ValueError):
                        require_line_floor(scope, *values)

    def test_cli_rejects_one_lost_line_even_if_percentage_is_inflated(self):
        with tempfile.TemporaryDirectory() as tmp:
            report = Path(tmp) / 'report'
            for scope, (minimum, total) in LINE_FLOORS.items():
                for delta in [0, -1]:
                    with self.subTest(scope=scope, delta=delta):
                        covered = minimum + delta
                        if scope == 'frontend':
                            cli = ['vitest_coverage.py', '--summary']
                            report.write_text(json.dumps({'total': {
                                key: dict(total=total, covered=covered, pct=100) for key in METRIC_ORDER
                            }}))
                        else:
                            cli = ['jacoco_coverage.py', '--xml']
                            root = ET.Element('report')
                            for key in COUNTER_ORDER:
                                ET.SubElement(root, 'counter', type=key, covered=str(covered), missed=str(total - covered))
                            ET.ElementTree(root).write(report)
                        result = subprocess.run([sys.executable, *cli, str(report), '--line-floor', scope],
                                                cwd=ROOT / 'scripts', capture_output=True, text=True, timeout=10)
                        self.assertEqual(result.returncode, 0 if delta == 0 else 2, result.stderr)
                        if delta:
                            self.assertIn('below', result.stderr)

    def test_full_build_and_weekly_check_all_three_reports(self):
        for path in ['scripts/ci_verify_application.sh', '.github/workflows/scheduled-qualification.yml']:
            text = (ROOT / path).read_text(encoding='utf-8')
            for scope in LINE_FLOORS:
                self.assertEqual(text.count('--line-floor ' + scope), 1)
        for script in ('coverage_floor', 'jacoco_coverage', 'vitest_coverage', 'tests/test_coverage_gate_contract'):
            self.assertTrue(needs_release_build([f'scripts/{script}.py']))

    def test_jacoco_agent_includes_every_production_package(self):
        java = ROOT / 'backend-repo' / 'src/main/java'
        pom = ET.parse(ROOT / 'backend-repo/pom.xml')
        ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
        goals = [execution for execution in pom.findall('.//m:execution', ns)
                 if execution.findtext('m:goals/m:goal', namespaces=ns) == 'prepare-agent']
        self.assertEqual(len(goals), 1)
        include = goals[0].findtext('m:configuration/m:includes/m:include', namespaces=ns)
        self.assertEqual(include, 'com.weepwood.imgapi.*')
        sources = list(java.rglob('*.java'))
        self.assertTrue(sources)
        for source in sources:
            package = re.search(r'^\s*package\s+([\w.]+)\s*;', source.read_text(encoding='utf-8'), re.M)
            self.assertIsNotNone(package, source)
            self.assertTrue((package.group(1) + '.').startswith(include[:-1]), source)
