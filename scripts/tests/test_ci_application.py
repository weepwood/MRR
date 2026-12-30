import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import textwrap
import unittest

ROOT = Path(__file__).resolve().parents[2]


@unittest.skipUnless(os.name == 'posix' and shutil.which('bash'), 'Linux CI driver')
class ApplicationTest(unittest.TestCase):
    def simulate(self, full, frontend, fail=''):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for name in ('backend-repo', 'frontend-fantastic-admin'):
                (root / name).mkdir()
            (root / 'deploy/windows-manager').mkdir(parents=True)
            (root / 'backend-repo/mvnw').write_text("""
echo "maven $*" >> "$RUNNER_TEMP/log"
: > "$RUNNER_TEMP/backend-start"
if [[ "$FULL" == true ]]; then
  for i in {1..150}; do [[ -f "$RUNNER_TEMP/manager-start" ]] && break; sleep .02; done
  test -f "$RUNNER_TEMP/manager-start" || exit 92
fi
if [[ "$FRONTEND" == true ]]; then
  for i in {1..100}; do [[ -f "$RUNNER_TEMP/install" ]] && break; sleep .02; done
  test -f "$RUNNER_TEMP/install" || exit 91
fi
[[ "$FAIL" != maven ]]
""")
            # Shell functions preserve directory changes, errexit and real background jobs
            # without starting a fresh shell for each of the simulated build tools.
            harness = """
record_call() {
  local cmd="$1"
  shift
  case "$cmd" in
    npm|go) echo "$cmd $*" >> "$RUNNER_TEMP/log" ;;
    *) echo "$*" >> "$RUNNER_TEMP/log" ;;
  esac
  if [[ "$cmd" == python && "$1" == scripts/release_baseline.py ]]; then
    : > "$RUNNER_TEMP/manager-start"
    for i in {1..150}; do [[ -f "$RUNNER_TEMP/backend-start" ]] && break; sleep .02; done
    test -f "$RUNNER_TEMP/backend-start" || exit 93
  fi
  if [[ "$1" == install ]]; then : > "$RUNNER_TEMP/install"; fi
  if [[ -n "$FAIL" && "$cmd $*" == *"$FAIL"* ]]; then
    echo "injected $FAIL" >> "$RUNNER_TEMP/log"
    return 1
  fi
}
npm() { record_call npm "$@"; }
go() { record_call go "$@"; }
pnpm() { record_call pnpm "$@"; }
python() { record_call python "$@"; }
source "$1"
"""
            env = dict(os.environ, RUNNER_TEMP=tmp,
                       FULL=full, FRONTEND=frontend, FAIL=fail, PRODUCT_VERSION='1.2.5',
                       SOURCE_SHA='a' * 40, MRR_BUILD_TIME='2026-12-30T00:00:00Z',
                       GITHUB_STEP_SUMMARY=str(root / 'summary'))
            result = subprocess.run(['bash', '-c', harness, 'ci-test', str(ROOT / 'scripts/ci_verify_application.sh')],
                                    env=env, cwd=root, capture_output=True, text=True, timeout=10)
            log = (root / 'log').read_text()
            self.assertEqual(result.returncode == 0, not fail, result.stderr + log)
            self.assertEqual(log.count('maven '), 1)
            if fail and fail != 'maven':
                self.assertIn('injected ' + fail, log.splitlines())
            return log

    def test_runtime_downloads_overlap_and_any_failure_blocks_extraction(self):
        workflow = (ROOT / '.github/workflows/windows-release-package.yml').read_text(encoding='utf-8')
        step = workflow.split('- name: Download pinned Windows runtime', 1)[1].split('- name:', 1)[0]
        block = textwrap.dedent(step.split('run: |', 1)[1])
        # A sequential download would never reach the three-way barrier.
        script = """NGINX_VERSION=demo WINSW_VERSION=demo
curl() {
    local file="${!#}"
    touch "$file.started"
    for ((i=0; i<150; i++)); do
        if [[ -e $DOWNLOAD_DIR/nginx.zip.started && -e $DOWNLOAD_DIR/WinSW-x64.exe.started && -e $DOWNLOAD_DIR/LICENSE.txt.started ]]; then
            touch "$file.done"
            if [[ ${file##*/} == "$FAIL_FILE" ]]; then return 22; fi
            return 0
        fi
        sleep 0.02
    done
    return 99
}
""" + block
        files = ('nginx.zip', 'WinSW-x64.exe', 'LICENSE.txt')
        for fail in ('', *files):
            with self.subTest(fail=fail), tempfile.TemporaryDirectory() as tmp:
                result = subprocess.run(['bash', '-c', script], cwd=tmp, timeout=10, capture_output=True,
                                        env={**os.environ, 'FAIL_FILE': fail}, text=True)
                self.assertEqual(result.returncode, 22 if fail else 0, result.stderr)
                directory = Path(tmp, 'build/windows-runtime-download')
                self.assertEqual({p.name for p in directory.glob('*.done')}, {f + '.done' for f in files})

    def test_release_joins_both_pinned_downloads_and_rejects_either_failure(self):
        workflow = (ROOT / 'scripts/ci_verify_application.sh').read_text(encoding='utf-8')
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
        self.assertIn('-Dmrr.ci.forks=4', log)
        self.assertIn('--isolated-forks --fork-count 4', log)
        self.assertNotIn('jacoco.skip', log)
        self.assertEqual(log.count('jacoco_coverage.py'), 2)
        self.assertIn('vitest_coverage.py', log)
        self.assertIn('--line-floor backend-unit --xml target/site/jacoco/jacoco.xml', log)
        self.assertIn('--line-floor backend-combined --xml target/site/jacoco-combined/jacoco.xml', log)
        self.assertIn('--line-floor frontend --summary coverage/coverage-summary.json', log)
        self.assertIn('test:coverage', log)
        self.assertIn('test:compat:chrome86', log)
        self.assertEqual(log.splitlines().count('build'), 1)
        self.assertIn('go test -count=1 -race ./...', log)
        self.assertIn('go run build.go ../../build/windows-manager/MRR-Manager.exe', log)
        self.assertIn('licenses.py', log)
        self.assertNotIn('lint:tsc', log)

    def test_backend_only_and_non_release(self):
        log = self.simulate('false', 'false')
        self.assertNotIn('install', log)
        self.assertIn('-Djacoco.skip=true', log)
        self.assertIn('check_test_execution.py', log)
        self.assertIn('check_unit_execution.py', log)
        application = self.simulate('false', 'true')
        self.assertIn('test:run', application)
        for fast in (log, application):
            self.assertNotIn('--line-floor', fast)
            self.assertNotIn('npm ci', fast)
            self.assertNotIn('go run', fast)

    def test_parallel_failures_block_packaging(self):
        for stage in ('maven', 'install', 'test:coverage', 'pnpm build', 'test:compat', 'jacoco_coverage', 'vitest_coverage',
                      '--line-floor backend-combined', 'check_unit_execution', 'check_test_execution', 'npm ci', 'npm run build', 'release_baseline.py manifest',
                      'mod verify', 'prepare-postgres', 'prepare-webview2', 'vet', '-race', 'MRR-Manager.exe', 'licenses.py'):
            with self.subTest(stage=stage):
                self.simulate('true', 'true', stage)


class UnitExecutionTest(unittest.TestCase):
    def test_all_full_unit_jobs_check_surefire(self):
        for filename in ['.github/workflows/quality-gate.yml', '.github/workflows/scheduled-qualification.yml',
                         '.github/workflows/standalone-jar-release.yml',
                         'scripts/ci_verify_application.sh']:
            self.assertIn('scripts/check_unit_execution.py --reports', (ROOT / filename).read_text())

    def test_maven_builds_use_configured_repositories_and_keep_dependency_resolution(self):
        for name in ('.github/workflows/quality-gate.yml', '.github/workflows/scheduled-qualification.yml',
                     '.github/workflows/standalone-jar-release.yml', 'scripts/ci_verify_application.sh'):
            with self.subTest(name=name):
                commands = [line.split() for line in (ROOT / name).read_text().splitlines() if 'mvnw -B' in line]
                self.assertTrue(commands)
                for command in commands:
                    self.assertIn('--ignore-transitive-repositories', command)
                    self.assertTrue({'-o', '--offline'}.isdisjoint(command))

    def test_standalone_packages_once_and_keeps_coverage(self):
        source = (ROOT / '.github/workflows/standalone-jar-release.yml').read_text()
        commands = [line for line in source.splitlines() if 'bash ./mvnw' in line]
        self.assertEqual(len(commands), 1)
        self.assertTrue(commands[0].endswith(' clean package'))
        self.assertNotIn('skip', commands[0].lower())
        self.assertNotIn(' test ', commands[0])

    def test_nested_cases_count_once_and_missing_incomplete_or_skipped_evidence_fails(self):
        from scripts.check_unit_execution import validate_units

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            source = root / 'java'
            (source / 'app/integration').mkdir(parents=True)
            (source / 'app/OneTest.java').touch()
            (source / 'app/integration/OtherTest.java').touch()
            report = root / 'TEST-app.OneTest.xml'
            case = '<testcase classname="app.OneTest$Nested" name="sample"/>'
            suite = '<testsuite tests="1" skipped="0" errors="0" failures="0">' + case + '</testsuite>'
            report.write_text(suite)
            self.assertEqual(validate_units(root, source), [])
            for invalid in [suite.replace('OneTest', 'OtherTest'), suite.replace('tests="1"', 'tests="2"'),
                            suite.replace('skipped="0"', 'skipped="1"'), suite.replace('/>', '><skipped/></testcase>'),
                            suite.replace('tests="1"', 'tests="2"').replace(case, case * 2), '<invalid>']:
                with self.subTest(report=invalid):
                    report.write_text(invalid)
                    self.assertTrue(validate_units(root, source))
            report.unlink()
            self.assertTrue(validate_units(root, source))


class ForkEvidenceTest(unittest.TestCase):
    def test_shard_ownership_and_failure_propagation(self):
        workflow = (ROOT / '.github/workflows/quality-gate.yml').read_text()
        backend = workflow.split('\n  backend:\n', 1)[1].split('\n  integration:\n', 1)[0]
        self.assertIn('fail-fast: false', backend)
        self.assertIn("""fromJSON(needs.scope.outputs.postgres == 'true' && '["unit","postgres"]' || '["unit"]')""", backend)
        unit, database = backend.split('- name: Unit tests and optional recovery package')[1].split('- name: Actual PostgreSQL shard')
        database, artifacts = database.split('- name: Share the same backend JAR')
        self.assertIn("if: matrix.shard == 'unit'", unit)
        self.assertIn("needs.scope.outputs.postgres == 'true' || needs.scope.outputs.recovery == 'true'", unit)
        self.assertIn('clean "$GOAL"', unit)
        self.assertIn('check_unit_execution.py', unit)
        self.assertIn("if: matrix.shard == 'postgres'", database)
        self.assertIn('clean test-compile failsafe:integration-test failsafe:verify', database)
        self.assertIn('check_test_execution.py', database)
        for step in (unit, database):
            self.assertIn('set -euo pipefail', step)
            for forbidden in ('skipTests', 'skipITs', 'continue-on-error', '|| true'):
                self.assertNotIn(forbidden, step)
        self.assertIn("if: matrix.shard == 'unit' && needs.scope.outputs.recovery == 'true'", artifacts)
        self.assertIn('backend-failure-${{ matrix.shard }}-', artifacts)
        self.assertIn('needs: [scope, backend, integration]', workflow)
        self.assertIn('frontend, backend, integration', workflow.split('  pr-gate:', 1)[1])

    def test_type_metadata_is_narrow_and_cannot_replace_invocation(self):
        workflow = (ROOT / '.github/workflows/quality-gate.yml').read_text()
        cache = workflow.split('- name: Reuse exact type analysis', 1)[1].split('- name:', 1)[0]
        self.assertNotIn('restore-keys', cache)
        self.assertEqual(cache.count('.tsbuildinfo'), 2)
        for source in ('src/**', 'vite/**', 'tsconfig*.json', 'pnpm*.yaml', '.node-version', 'package.json'):
            self.assertIn('frontend-fantastic-admin/' + source, cache)
        self.assertIn('pnpm lint:tsc', workflow)
        self.assertIn('pnpm test:run', workflow)
        self.assertNotIn('fsModuleCache', workflow)
        weekly = (ROOT / '.github/workflows/scheduled-qualification.yml').read_text()
        self.assertIn('node --test scripts/type-cache.test.mjs', weekly)
        self.assertNotIn('tsbuildinfo', (ROOT / '.github/workflows/windows-release-package.yml').read_text())

    def test_pr_forks_are_conditional_and_require_all_reports(self):
        workflow = (ROOT / '.github/workflows/quality-gate.yml').read_text(encoding='utf-8')
        service = "matrix.shard == 'postgres' && 'postgres:16-alpine' || ''"
        self.assertEqual(workflow.count(service), 4)
        for port in ('5431', '5432', '5433', '5434'):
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
                    f'<property name="mrr.ci.port" value="{port}"/></properties>'
                    f'<testcase name="probe" classname="Probe{port}PostgresqlIT"/></testsuite>')
                self.assertEqual(validate(root, isolated_forks=True) == [], port == '5432')

    def test_four_database_jobs_provision_every_declared_port_and_verify_all_reports(self):
        for name in ('quality-gate', 'scheduled-qualification', 'windows-release-package'):
            text = (ROOT / f'.github/workflows/{name}.yml').read_text()
            for n in range(1, 5):
                self.assertIn(f"ports: ['543{n}:5432']", text)
            if name == 'windows-release-package':
                self.assertIn('bash scripts/ci_verify_application.sh', text)
                text = (ROOT / 'scripts/ci_verify_application.sh').read_text()
            self.assertIn('-Dmrr.ci.portPrefix=543 -Dmrr.ci.forks=4', text)
            self.assertIn('--isolated-forks --fork-count 4', text)

    def test_four_fork_evidence_rejects_missing_unexpected_or_duplicate_port_sets(self):
        from scripts.check_test_execution import validate
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for port in ('5431', '5432', '5433', '5434', '5435'):
                (root / f'TEST-{port}.xml').write_text(
                    f'<testsuite name="T{port}PostgresqlIT" tests="1"><properties>'
                    f'<property name="mrr.ci.port" value="{port}"/></properties>'
                    f'<testcase name="probe" classname="T{port}PostgresqlIT"/></testsuite>')
                self.assertEqual(validate(root, isolated_forks=True, fork_count=4) == [], port == '5434')
                self.assertEqual(validate(root, local_fork_ports=(5431, 5432, 5433, 5434)) == [], port == '5434')
                self.assertTrue(validate(root, local_fork_ports=(5431, 5432, 5432, 5433)))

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
