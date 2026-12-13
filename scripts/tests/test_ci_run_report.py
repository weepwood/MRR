"""Read-only CI reports must not conflate pending, skipped, and failed work."""
import unittest
from scripts.ci_run_report import summarize

START = '2026-12-07T00:00:00Z'
END = '2026-12-07T00:10:00Z'


def run(number, conclusion, workflow='quality-gate', status='completed', **extra):
    return dict(databaseId=number, workflowName=workflow, status=status,
                conclusion=conclusion, createdAt=START, updatedAt=END, **extra)


class CiRunReportTest(unittest.TestCase):
    def test_statuses_and_bot_failures_are_distinct(self):
        report = summarize([run(1, 'success'), run(2, 'failure'),
                            run(3, 'failure', 'Dependabot Updates'),
                            run(4, 'cancelled'), run(5, '', status='in_progress')])
        self.assertEqual(report['counts'], {'success': 1, 'failure': 2, 'cancelled': 1, 'in_progress': 1})
        self.assertEqual(report['workflows']['Dependabot Updates']['counts'], {'failure': 1})
        self.assertEqual(report['workflows']['quality-gate']['completed_elapsed_seconds']['count'], 3)

    def test_jobs_measure_only_completed_timed_non_skipped_attempt(self):
        jobs = [{'databaseId': 11, 'name': 'build', 'status': 'completed', 'conclusion': 'failure',
                 'startedAt': START, 'completedAt': END},
                {'databaseId': 12, 'name': 'deploy', 'status': 'completed', 'conclusion': 'skipped',
                 'startedAt': START, 'completedAt': END},
                {'databaseId': 13, 'name': 'e2e', 'status': 'in_progress', 'conclusion': '',
                 'startedAt': START, 'completedAt': None}]
        report = summarize([run(1, '', status='in_progress')], [{'databaseId': 1, 'attempt': 2, 'jobs': jobs}])
        details = report['job_samples'][0]
        self.assertEqual(details['attempt'], 2)
        self.assertEqual(details['completed_job_seconds'], 600)
        self.assertEqual(details['timed_jobs'], 1)
        self.assertEqual(details['failed_jobs'], ['build'])
        self.assertEqual(details['counts'], {'failure': 1, 'skipped': 1, 'in_progress': 1})
        self.assertNotIn('billing_minutes', details)

    def test_invalid_duplicate_and_missing_duration_are_not_silently_counted(self):
        with self.assertRaises(ValueError):
            summarize([run(1, 'success'), run(1, 'failure')])
        with self.assertRaises(ValueError):
            summarize([run(1, '')])
        with self.assertRaises(ValueError):
            summarize([run(1, 'success')], [{'databaseId': 2, 'attempt': 1, 'jobs': []}])
        r = run(1, 'success'); r['updatedAt'] = None
        report = summarize([r])
        self.assertEqual(report['workflows']['quality-gate']['completed_elapsed_seconds']['count'], 0)
        self.assertEqual(report['workflows']['quality-gate']['completed_elapsed_seconds']['missing'], 1)

    def test_percentiles_and_window(self):
        rows = [run(1, 'success'), run(2, 'failure')]
        rows[1]['updatedAt'] = '2026-12-07T00:20:00Z'
        report = summarize(rows)
        timing = report['workflows']['quality-gate']['completed_elapsed_seconds']
        self.assertEqual((timing['p50'], timing['p95']), (600, 1200))
        self.assertEqual(report['created_window'], {'from': START, 'to': START})
