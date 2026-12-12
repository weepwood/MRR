import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from scripts import local_backend_verify as runner


class NativeBackendVerifyTest(unittest.TestCase):
    def test_environment_does_not_inherit_business_connections(self):
        with patch.dict(os.environ, {
            "PATH": "/usr/bin", "HOME": "/synthetic",
            "MRR_TEST_POSTGRES_URL": "forbidden",
            "MRR_TEST_POSTGRES_PASSWORD": "forbidden",
            "SPRING_DATASOURCE_URL": "forbidden",
            "PGHOST": "forbidden", "JAVA_TOOL_OPTIONS": "forbidden",
            "MAVEN_OPTS": "forbidden", "OSS_SECRET_KEY": "forbidden",
        }, clear=True):
            env = runner.clean_environment(Path("/java"))
        self.assertEqual(env["JAVA_HOME"], "/java")
        self.assertNotIn("forbidden", env.values())
        self.assertNotIn("MRR_TEST_POSTGRES_URL", env)
        self.assertNotIn("SPRING_DATASOURCE_URL", env)
        self.assertGreater(len(env["JWT_SECRET_KEY"]), 32)

    def test_lifecycle_acceptance_includes_migrations_audit_repair_and_retention(self):
        required = {"FlywayFreshDatabasePostgresqlIT", "DataRelationOverviewPostgresqlIT",
                    "RepairOrderTransactionPostgresqlIT", "InternalDisclosureAuditPostgresqlIT",
                    "AvailabilityRetentionPostgresqlIT", "DataExchangeValidationPostgresqlIT"}
        self.assertTrue(required.issubset(runner.expected_integrations("lifecycle-acceptance")))
        command = runner.maven_command("lifecycle-acceptance")
        for test in ["ControllerAccessPolicyTest", "LogControllerTest", "LogRetentionCleanerTest"]:
            self.assertIn(test, next(arg for arg in command if arg.startswith("-Dtest="))[7:].split(","))

    def test_relation_review_does_not_replace_lifecycle_experiments(self):
        self.assertIn("DataRelationOverviewPostgresqlIT", runner.expected_integrations("relation-review"))
        self.assertIn("ArchiveRelationLifecycleExperiment", runner.expected_integrations("relation-lifecycle"))

    def test_scope_only_uses_explicit_tests_and_clean_verify(self):
        command = runner.maven_command("patient-link")
        self.assertEqual(command[-2:], ["clean", "verify"])
        expected = runner.expected_integrations("patient-link")
        self.assertEqual(len(expected), 6)
        self.assertIn("RepairOrderTransactionPostgresqlIT", expected)
        self.assertIn("FlywayFreshDatabasePostgresqlIT", expected)
        self.assertIn("RepairOrderTransactionPostgresqlIT",
                      runner.expected_integrations("all"))
        self.assertNotIn("-DskipTests", command)

    def simulate_lab(self, *, maven_exit=0, matching_cluster=True, report_problems=()):
        # All subprocess calls in this test are synthetic; no PostgreSQL process
        # is launched and no external server is accessed.
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        lab = Path(temporary.name) / "mrr-it-synthetic"
        lab.mkdir()
        seen = []

        def fake_run(args, **kwargs):
            args = [str(arg) for arg in args]
            name = Path(args[0]).name
            seen.append((args, kwargs))
            stdout = ""
            code = 0
            if name == "initdb":
                (lab / "data").mkdir()
                password_file = Path(args[args.index("--pwfile") + 1])
                self.assertEqual(password_file.stat().st_mode & 0o777, 0o600)
            elif name == "psql":
                stdout = str(lab / ("data" if matching_cluster else "unexpected"))
            elif name == "mvnw":
                code = maven_exit
                self.assertEqual(kwargs["env"]["MRR_TEST_POSTGRES_URL"],
                                 "jdbc:postgresql://127.0.0.1:41234/imgapi")
            return subprocess.CompletedProcess(args, code, stdout, "")

        with patch.object(runner.tempfile, "mkdtemp", return_value=str(lab)), \
             patch.object(runner.shutil, "disk_usage") as disk, \
             patch.object(runner, "local_port", return_value=41234), \
             patch.object(runner.subprocess, "run", side_effect=fake_run), \
             patch("scripts.check_test_execution.validate", return_value=list(report_problems)):
            disk.return_value.free = 10 * runner.MIN_FREE_BYTES
            if matching_cluster:
                result = runner.run_lab(Path("/pg"), {"PATH": "/bin"}, "patient-link")
            else:
                with self.assertRaisesRegex(RuntimeError, "identity mismatch"):
                    runner.run_lab(Path("/pg"), {"PATH": "/bin"}, "patient-link")
                result = 1
        self.assertFalse((lab / "init-password").exists())
        self.assertTrue(any(Path(args[0]).name == "pg_ctl" and "stop" in args
                            for args, _ in seen))
        return result, lab, seen

    def test_success_stops_and_removes_only_new_data(self):
        result, lab, _ = self.simulate_lab()
        self.assertEqual(result, 0)
        self.assertFalse((lab / "data").exists())
        self.assertTrue((lab / "maven.log").is_file())

    def test_failed_maven_retains_synthetic_data_for_diagnosis(self):
        result, lab, _ = self.simulate_lab(maven_exit=2)
        self.assertEqual(result, 2)
        self.assertTrue((lab / "data").is_dir())

    def test_missing_report_is_failure_even_if_maven_is_green(self):
        result, lab, _ = self.simulate_lab(report_problems=("missing report",))
        self.assertEqual(result, 1)
        self.assertTrue((lab / "data").is_dir())

    def test_wrong_cluster_identity_never_runs_maven_or_createdb(self):
        _, lab, seen = self.simulate_lab(matching_cluster=False)
        self.assertTrue((lab / "data").is_dir())
        self.assertFalse(any(Path(args[0]).name in ("mvnw", "createdb")
                             for args, _ in seen))

    def test_shadow_report_requires_explicit_expected_name_and_zero_failures(self):
        from scripts.check_test_execution import validate
        expected = runner.expected_integrations("r3-shadow")
        self.assertEqual(expected, {"ArchiveIdentityShadowExperiment"})
        self.assertNotIn("ArchiveIdentityShadowExperiment", runner.expected_integrations("all"))
        with tempfile.TemporaryDirectory() as tmp:
            reports = Path(tmp)
            report = reports / "TEST-shadow.xml"
            def write(tests=1, failures=0, skipped=0, errors=0):
                report.write_text(
                    f'<testsuite name="example.ArchiveIdentityShadowExperiment" tests="{tests}" '
                    f'failures="{failures}" skipped="{skipped}" errors="{errors}"/>',
                    encoding="utf-8")
            self.assertTrue(validate(reports, expected))
            write()
            self.assertEqual(validate(reports, expected), [])
            self.assertTrue(validate(reports))
            for values in ((0,0,0,0),(1,1,0,0),(1,0,1,0),(1,0,0,1)):
                write(*values)
                self.assertTrue(validate(reports, expected))

    def test_http_scope_requires_explicit_experiment_and_clean_verify(self):
        self.assertEqual(runner.expected_integrations("r3-http"), {"ArchiveReadHttpExperiment"})
        self.assertNotIn("ArchiveReadHttpExperiment", runner.expected_integrations("all"))
        command = runner.maven_command("r3-http")
        self.assertIn("-Dmrr.test.r3.http.synthetic=true", command)
        self.assertEqual(command[-2:], ["clean", "verify"])
