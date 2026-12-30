from pathlib import Path
import tempfile
import unittest

from scripts.check_test_execution import fork_summary, validate


class TestExecutionTest(unittest.TestCase):
    def check(self, xml):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            (root / "TEST-TestPostgresqlIT.xml").write_text(xml, encoding="utf-8")
            return validate(root)

    def test_fork_summary_compares_suite_totals_in_port_order(self):
        self.assertEqual([], fork_summary({}))
        self.assertEqual([], fork_summary({"5431": [3.0]}))
        self.assertEqual([
            "PostgreSQL suite totals per fork: 2.75s, 3.50s, 1.00s",
            "PostgreSQL longest minus shortest fork: 2.50s",
        ], fork_summary({"5433": [1.0], "5431": [2.5, 0.25], "5432": [3.5]}))

    def test_rejects_invalid_durations(self):
        for value in ("-1", "nan", "inf", "x"):
            with self.subTest(value=value):
                self.assertTrue(self.check(
                    f'<testsuite name="app.TestPostgresqlIT" tests="1" time="{value}">'
                    '<testcase name="a" classname="app.TestPostgresqlIT"/></testsuite>'))

    def test_requires_a_postgresql_report(self):
        with tempfile.TemporaryDirectory() as folder:
            self.assertTrue(validate(Path(folder)))

    def test_rejects_skipped_or_failed_postgresql_tests(self):
        for attribute in ('skipped="1"', 'failures="1"', 'errors="1"'):
            self.assertTrue(self.check(
                f'<testsuite name="app.TestPostgresqlIT" tests="1" {attribute}>'
                '<testcase name="a" classname="app.TestPostgresqlIT"/></testsuite>'))

    def test_accepts_executed_tests(self):
        self.assertEqual([], self.check(
            '<testsuite name="app.TestPostgresqlIT" tests="2" failures="0" errors="0" skipped="0">'
            '<testcase name="a" classname="app.TestPostgresqlIT"/>'
            '<testcase name="b" classname="app.TestPostgresqlIT"/></testsuite>'))

    def test_rejects_inconsistent_case_evidence_even_with_success_counters(self):
        case = '<testcase name="same" classname="app.TestPostgresqlIT"/>'
        for tests, body in ((2, case), (2, case + case), (1, '<testcase/>'),
                            (1, case.replace('app.Test', 'app.Other')),
                            (1, case.replace('/>', '><skipped/></testcase>'))):
            with self.subTest(body=body):
                self.assertTrue(self.check(
                    f'<testsuite name="app.TestPostgresqlIT" tests="{tests}">{body}</testsuite>'))

    def test_missing_sources_and_duplicate_nonstandard_suite_are_rejected(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            report = '<testsuite name="app.LogMapperIT" tests="1"><testcase classname="app.LogMapperIT" name="probe"/></testsuite>'
            (root / "TEST-a.xml").write_text(report)
            self.assertEqual([], validate(root, {"LogMapperIT"}))
            self.assertIn("No PostgreSQL test sources found", validate(root, set()))
            (root / "TEST-b.xml").write_text(report)
            findings = validate(root, {"LogMapperIT"})
            self.assertIn("LogMapperIT: duplicate report", findings)
            self.assertIn("LogMapperIT: duplicate test execution", findings)

    def test_rejects_empty_suite(self):
        self.assertTrue(self.check('<testsuite name="app.TestPostgresqlIT" tests="0"/>'))
