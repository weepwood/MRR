import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


@unittest.skipUnless(os.name == 'posix' and shutil.which('bash'), 'Linux CI driver')
class ApplicationTest(unittest.TestCase):
    def simulate(self, full, frontend, fail=''):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for name in ('backend-repo', 'frontend-fantastic-admin', 'bin'):
                (root / name).mkdir()
            (root / 'backend-repo/mvnw').write_text("""
echo "maven $*" >> "$RUNNER_TEMP/log"
if [[ "$FRONTEND" == true ]]; then
  for i in {1..100}; do [[ -f "$RUNNER_TEMP/install" ]] && break; sleep .02; done
  test -f "$RUNNER_TEMP/install" || exit 91
fi
[[ "$FAIL" != maven ]]
""")
            for command in ('pnpm', 'python'):
                fake = root / 'bin' / command
                fake.write_text("""#!/bin/bash
echo "$*" >> "$RUNNER_TEMP/log"
if [[ "$1" == install ]]; then touch "$RUNNER_TEMP/install"; fi
[[ -z "$FAIL" || "$*" != *"$FAIL"* ]]
""")
                fake.chmod(0o755)
            env = dict(os.environ, PATH=f"{root}/bin:{os.environ['PATH']}", RUNNER_TEMP=tmp,
                       FULL=full, FRONTEND=frontend, FAIL=fail, PRODUCT_VERSION='1.2.5',
                       GITHUB_STEP_SUMMARY=str(root / 'summary'))
            result = subprocess.run(['bash', str(ROOT / 'scripts/ci_verify_application.sh')],
                                    env=env, cwd=root, capture_output=True, text=True, timeout=10)
            log = (root / 'log').read_text()
            self.assertEqual(result.returncode == 0, not fail, result.stderr + log)
            self.assertEqual(log.count('maven '), 1)
            return log

    def test_release_joins_both_pinned_downloads_and_rejects_either_failure(self):
        workflow = (ROOT / '.github/workflows/windows-release-package.yml').read_text(encoding='utf-8')
        start = workflow.index('go run build.go --prepare-webview2')
        block = workflow[start:workflow.index('go vet ./...', start)]
        script = """set -euo pipefail
go() {
    echo "$3"
    test "$3" != "$FAIL"
}
""" + block
        downloads = ['--prepare-webview2', '--prepare-postgres']
        for failed in ['', *downloads]:
            with self.subTest(failed=failed):
                result = subprocess.run(['bash', '-c', script], capture_output=True,
                                        env={**os.environ, 'FAIL': failed}, text=True, timeout=5)
                self.assertCountEqual(result.stdout.splitlines(), downloads)
                self.assertEqual(result.returncode == 0, not failed, result.stderr)

    def test_full_coverage_and_single_typecheck(self):
        log = self.simulate('true', 'true')
        self.assertIn('-Pci-isolated-it', log)
        self.assertNotIn('jacoco.skip', log)
        self.assertEqual(log.count('jacoco_coverage.py'), 2)
        self.assertIn('vitest_coverage.py', log)
        self.assertIn('test:coverage', log)
        self.assertIn('test:compat:chrome86', log)
        self.assertEqual(log.splitlines().count('build'), 1)
        self.assertNotIn('lint:tsc', log)

    def test_backend_only_and_non_release(self):
        log = self.simulate('false', 'false')
        self.assertNotIn('install', log)
        self.assertIn('-Djacoco.skip=true', log)
        self.assertIn('check_test_execution.py', log)
        self.assertIn('test:run', self.simulate('false', 'true'))

    def test_parallel_failures_block_packaging(self):
        for stage in ('maven', 'install', 'test:coverage', 'build', 'test:compat', 'jacoco_coverage', 'vitest_coverage'):
            with self.subTest(stage=stage):
                self.simulate('true', 'true', stage)


class ForkEvidenceTest(unittest.TestCase):
    def test_pr_forks_are_conditional_and_require_both_reports(self):
        workflow = (ROOT / '.github/workflows/quality-gate.yml').read_text(encoding='utf-8')
        service = "needs.scope.outputs.postgres == 'true' && 'postgres:16-alpine' || ''"
        self.assertEqual(workflow.count(service), 2)
        for port in ('5431', '5432'):
            self.assertIn(f"ports: ['{port}:5432']", workflow)
        self.assertIn('-Pci-isolated-it -Dmrr.ci.portPrefix=543', workflow)
        self.assertIn('--reports backend-repo/target/failsafe-reports --isolated-forks', workflow)

    def test_missing_or_unexpected_database_fails(self):
        from scripts.check_test_execution import validate
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for port in ('5431', '5432', '5433'):
                (root / f'TEST-{port}.xml').write_text(
                    f'<testsuite name="Probe{port}PostgresqlIT" tests="1"><properties>'
                    f'<property name="mrr.ci.port" value="{port}"/></properties></testsuite>')
                self.assertEqual(validate(root, isolated_forks=True) == [], port == '5432')

    def test_typecheck_is_owned_by_each_build_exactly_once(self):
        import json
        scripts = json.loads((ROOT / 'frontend-fantastic-admin/package.json').read_text())['scripts']
        workflows = ROOT / '.github/workflows'
        for name, command in [('frontend-mock.yml', 'build:mock'), ('standalone-jar-release.yml', 'build')]:
            source = (workflows / name).read_text()
            self.assertIn('pnpm ' + command, source)
            self.assertNotIn('pnpm lint:tsc', source)
            self.assertIn('vue-tsc -b && vite build', scripts[command])
        quality = (workflows / 'quality-gate.yml').read_text()
        self.assertIn('pnpm lint:tsc', quality)
        self.assertIn('pnpm exec vite build', quality)
        self.assertNotIn('pnpm build\n', quality)
