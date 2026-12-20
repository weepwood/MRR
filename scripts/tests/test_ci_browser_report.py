import copy
import unittest
from pathlib import Path

from scripts.ci_build_scope import needs_release_build
from scripts.ci_targeted_e2e import select_plan

ROOT = Path(__file__).resolve().parents[2]


class BrowserWorkflowTest(unittest.TestCase):
    def test_shared_workflow_and_verifier_are_release_inputs(self):
        for path in ('.github/workflows/mock-chromium.yml', 'scripts/ci_browser_report.py'):
            self.assertTrue(needs_release_build([path]), path)
            self.assertTrue(select_plan([path])[0], path)

    def test_full_is_sharded_but_targeted_runs_only_once(self):
        source = (ROOT / '.github/workflows/mock-chromium.yml').read_text()
        self.assertIn("inputs.full && '[1,2,3,4,5,6,7,8]' || '[1]'", source)
        self.assertIn('fail-fast: false', source)
        self.assertIn('--workers=2', source)
        self.assertIn('TOTAL: ${{ strategy.job-total }}', source)
        self.assertIn('--shard="${SHARD}/${TOTAL}"', source)
        self.assertIn('install --with-deps --only-shell chromium', source)
        self.assertIn('ci_targeted_e2e.py run', source)
        self.assertIn('ci_browser_report.py', source)
        self.assertIn('if-no-files-found: error', source)
        self.assertNotIn('continue-on-error', source)
        self.assertEqual(source.count('name: mock-'), 2)
        for line in source.splitlines():
            if 'name: mock-' in line:
                for key in ('github.run_attempt', 'github.run_id', 'matrix.shard'):
                    self.assertIn(key, line)

    def test_box_and_patient_edits_cover_detail_dialog(self):
        for domain in ('archive-boxes', 'patients'):
            _, specs = select_plan([f'frontend-fantastic-admin/src/views/{domain}/index.vue'])
            self.assertIn('e2e/dialog-close-continuity.spec.ts', specs)


def report():
    def spec(project):
        return dict(id=project + '-id', tests=[dict(projectName=project, status='expected',
                                                   results=[dict(status='passed')])])
    return dict(config=dict(shard=dict(current=1, total=8)), errors=[],
                suites=[dict(specs=[spec('warmup')], suites=[dict(specs=[spec('chromium')])])])


class ReportTest(unittest.TestCase):
    def setUp(self):
        from scripts.ci_browser_report import verify
        self.verify = verify
        self.plan = report()
        self.actual = copy.deepcopy(self.plan)
        self.rows = self.actual['suites'][0]['suites'][0]['specs']

    def test_last_shard_requires_complete_matrix(self):
        for data in (self.plan, self.actual):
            data['config']['shard']['current'] = 8
        self.assertEqual(self.verify(self.plan, self.actual, 8), (1, 0))
        self.actual['config']['shard']['total'] = 2
        with self.assertRaises(ValueError):
            self.verify(self.plan, self.actual, 8)

    def test_retry_is_visible(self):
        test = self.rows[0]['tests'][0]
        test['status'] = 'flaky'
        test['results'].insert(0, dict(status='failed'))
        self.assertEqual(self.verify(self.plan, self.actual, 1), (1, 1))

    def test_reject_missing_duplicate_and_replaced_case(self):
        for ids in ([], ['chromium-id', 'chromium-id'], ['another']):
            with self.subTest(ids=ids), self.assertRaises(ValueError):
                self.rows[:] = [dict(self.plan['suites'][0]['suites'][0]['specs'][0], id=i) for i in ids]
                self.verify(self.plan, self.actual, 1)

    def test_skipped_failed_and_empty_attempt_are_not_success(self):
        test = self.rows[0]['tests'][0]
        for status in ('skipped', 'failed', 'timedOut', 'interrupted', None):
            test['results'] = [dict(status=status)] if status else []
            with self.subTest(status=status), self.assertRaises(ValueError):
                self.verify(self.plan, self.actual, 1)

    def test_wrong_shard_and_global_errors_are_blocking(self):
        with self.assertRaises(ValueError):
            self.verify(self.plan, self.actual, 2)
        self.actual['errors'] = ['setup failed']
        with self.assertRaises(ValueError):
            self.verify(self.plan, self.actual, 1)

    def test_unplanned_shard_outside_matrix_is_rejected(self):
        for data in (self.plan, self.actual):
            data['config']['shard']['current'] = 9
        with self.assertRaises(ValueError):
            self.verify(self.plan, self.actual, 9)

    def test_timings_include_all_attempts_without_titles(self):
        from scripts.ci_browser_report import slowest
        row = self.rows[0]
        row.update(file='test.spec.ts', line=7, title='private fixture')
        row['tests'][0].update(status='flaky', results=[dict(duration=3000), dict(duration=1000)])
        self.assertEqual(slowest(self.actual), [(4000, 'test.spec.ts', 7, 2)])
