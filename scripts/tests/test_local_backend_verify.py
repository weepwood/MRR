import errno
import os
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from scripts import local_backend_verify as runner


class NativeBackendVerifyTest(unittest.TestCase):
    def test_cleanup_only_retries_finder_metadata_after_shutdown(self):
        with tempfile.TemporaryDirectory() as tmp:
            directory = Path(tmp) / "data"
            directory.mkdir()
            other = directory / "unrecognized"
            other.touch()
            (directory / ".DS_Store").touch()
            with patch.object(runner.shutil, "rmtree", side_effect=OSError(errno.ENOTEMPTY, "nonempty")):
                with self.assertRaises(OSError):
                    runner._remove_stopped_data(directory)
                self.assertTrue(other.exists())
                other.unlink()
                runner._remove_stopped_data(directory)
            self.assertFalse(directory.exists())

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

    def test_all_scopes_exclude_local_profiles_from_the_test_artifact(self):
        for scope in runner.SCOPES:
            with self.subTest(scope=scope):
                command = runner.maven_command(scope)
                self.assertIn("-Dlocal.config.exclude=true", command)
                self.assertIn("--ignore-transitive-repositories", command)
                if scope == "ci-postgres":
                    self.assertEqual(command[-4:], ["clean", "test-compile", "failsafe:integration-test", "failsafe:verify"])
                    self.assertEqual(runner.expected_integrations(scope), runner.expected_integrations("all"))
                    self.assertIn("-Djacoco.skip=true", command)
                else:
                    self.assertEqual(command[-2:], ["clean", "verify"])

    def test_archive_governance_keeps_upgrade_and_current_writes_together(self):
        expected = runner.expected_integrations("archive-governance")
        self.assertTrue({"ArchiveGovernancePostgresqlIT", "FlywayFreshDatabasePostgresqlIT",
                         "DatabaseCheckPostgresqlIT", "DataExchangeValidationPostgresqlIT",
                         "DataQualityRepairOrderPostgresqlIT"}.issubset(expected))
        unit = next(flag for flag in runner.maven_command("archive-governance") if flag.startswith("-Dtest="))
        self.assertIn("GlobalExceptionHandlerTest", unit.removeprefix("-Dtest=").split(","))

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

    def simulate_lab(self, *, scope="patient-link", maven_exit=0, matching_cluster=True, report_problems=(), parallel=False, forks=2):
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
                Path(args[args.index("-D") + 1]).mkdir()
                password_file = Path(args[args.index("--pwfile") + 1])
                self.assertEqual(password_file.stat().st_mode & 0o777, 0o600)
            elif name == "psql":
                second = "41235" in args
                directory = "data2" if second else next(
                    (f"fork{n}" for n in range(2, forks + 1) if f"4123{n}" in args), "data")
                wrong = not matching_cluster or (matching_cluster == "first-only" and second)
                wrong |= matching_cluster == "wrong-fork" and directory == "fork2"
                wrong |= matching_cluster == "last-fork" and directory == f"fork{forks}"
                stdout = str(lab / ("unexpected" if wrong else directory))
            elif name == "mvnw":
                code = maven_exit
                self.assertEqual(kwargs["env"]["MRR_TEST_POSTGRES_URL"],
                                 "jdbc:postgresql://127.0.0.1:41231/imgapi" if parallel
                                 else "jdbc:postgresql://127.0.0.1:41234/imgapi")
            return subprocess.CompletedProcess(args, code, stdout, "")

        with patch.object(runner.tempfile, "mkdtemp", return_value=str(lab)), \
             patch.object(runner.shutil, "disk_usage") as disk, \
             patch.object(runner, "local_port", side_effect=[41235] if parallel else [41234, 41235]), \
             patch.object(runner, "fork_ports", return_value=tuple(range(41231, 41231 + forks))), \
             patch.object(runner.subprocess, "run", side_effect=fake_run), \
             patch("scripts.check_unit_execution.validate_units", return_value=[]), \
             patch("scripts.check_test_execution.validate", return_value=list(report_problems)):
            disk.return_value.free = 10 * runner.MIN_FREE_BYTES
            if matching_cluster is True:
                result = runner.run_lab(Path("/pg"), {"PATH": "/bin", "MAVEN_OPTS": "-Dmaven.repo.local=/cache"},
                                        scope, parallel=parallel, forks=forks)
            else:
                with self.assertRaisesRegex(RuntimeError, "identity mismatch"):
                    runner.run_lab(Path("/pg"), {"PATH": "/bin"}, scope, parallel=parallel, forks=forks)
                result = 1
        self.assertFalse((lab / "init-password").exists())
        self.assertTrue(any(Path(args[0]).name == "pg_ctl" and "stop" in args
                            for args, _ in seen))
        return result, lab, seen

    def test_native_backup_selects_real_rehearsal_with_isolated_tools(self):
        self.assertEqual(runner.expected_integrations("native-backup"), {"FlywayNativeBackupRehearsal"})
        result, _, seen = self.simulate_lab(scope="native-backup")
        self.assertEqual(result, 0)
        env = next(kwargs["env"] for args, kwargs in seen if Path(args[0]).name == "mvnw")
        self.assertEqual(env["MRR_TEST_PG_BIN"], "/pg")

    def test_all_checks_two_private_instances_and_cleans_both(self):
        result, lab, seen = self.simulate_lab(scope="all")
        self.assertEqual(result, 0)
        env = next(kwargs["env"] for args, kwargs in seen if Path(args[0]).name == "mvnw")
        self.assertEqual(env["MRR_TEST_POSTGRES_SECOND_URL"], "jdbc:postgresql://127.0.0.1:41235/imgapi")
        self.assertEqual(sum("stop" in args for args, _ in seen), 2)
        self.assertFalse((lab / "data2").exists())

    def test_forks_use_private_pair_and_separate_checkpoint_cluster(self):
        result, lab, seen = self.simulate_lab(scope="all", parallel=True)
        self.assertEqual(result, 0)
        args, kwargs = next(item for item in seen if Path(item[0][0]).name == "mvnw")
        self.assertEqual(args[-4:], ["-Pci-isolated-it", "-Dmrr.ci.portPrefix=4123", "clean", "verify"])
        self.assertEqual(kwargs["env"]["MRR_TEST_POSTGRES_SECOND_URL"], "jdbc:postgresql://127.0.0.1:41235/imgapi")
        self.assertEqual(kwargs["env"]["MAVEN_OPTS"], "-Dmaven.repo.local=/cache -XX:TieredStopAtLevel=1")
        self.assertNotIn("MRR_TEST_POSTGRES_DATA", kwargs["env"])
        self.assertEqual(sum("stop" in args for args, _ in seen), 3)
        for name in ("data", "data2", "fork2"):
            self.assertFalse((lab / name).exists())

    def test_wrong_fork_stops_both_before_maven_and_parallel_rejects_experiments(self):
        _, _, seen = self.simulate_lab(scope="all", parallel=True, matching_cluster="wrong-fork")
        self.assertFalse(any(Path(args[0]).name == "mvnw" for args, _ in seen))
        self.assertEqual(sum("stop" in args for args, _ in seen), 2)
        with self.assertRaisesRegex(ValueError, "scope all"):
            runner.run_lab(Path("/pg"), {}, "query-throughput", parallel=True)

    def test_parallel_reports_must_cover_exactly_both_assigned_ports(self):
        from scripts.check_test_execution import validate
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            for port in ("41231", "41232", "5432"):
                (root / f"TEST-{port}.xml").write_text(
                    f'<testsuite name="T{port}PostgresqlIT" tests="1"><properties>'
                    f'<property name="mrr.ci.port" value="{port}"/></properties>'
                    f'<testcase name="probe" classname="T{port}PostgresqlIT"/></testsuite>')
                problems = validate(root, local_fork_ports=(41231, 41232))
                self.assertEqual(problems == [], port == "41232")

    def test_expanded_forks_validate_every_cluster_and_reserve_an_independent_checkpoint_instance(self):
        for forks in (3, 4):
            with self.subTest(forks=forks):
                result, lab, seen = self.simulate_lab(scope="all", parallel=True, forks=forks)
                self.assertEqual(result, 0)
                args, kwargs = next(item for item in seen if Path(item[0][0]).name == "mvnw")
                self.assertIn(f"-Dmrr.ci.forks={forks}", args)
                self.assertTrue(kwargs["env"]["MRR_TEST_POSTGRES_SECOND_URL"].endswith(":41235/imgapi"))
                self.assertEqual(sum("stop" in a for a, _ in seen), forks + 1)
                self.assertFalse(any(p.is_dir() and p.name != "socket" for p in lab.iterdir()))
                _, _, seen = self.simulate_lab(scope="all", parallel=True, forks=forks, matching_cluster="last-fork")
                self.assertFalse(any(Path(a[0]).name == "mvnw" for a, _ in seen))
                self.assertEqual(sum("stop" in a for a, _ in seen), forks)

    def test_availability_regression_runs_real_application_first(self):
        self.assertEqual(runner.expected_integrations("availability-order"), {
            "OssCredentialApplicationPostgresqlIT", "AvailabilityRetentionPostgresqlIT",
            "AvailabilityHeartbeatPostgresqlIT",
        })
        self.assertIn("-Dfailsafe.runOrder=reversealphabetical", runner.maven_command("availability-order"))

    def test_ci_database_shard_is_explicit_isolated_and_fails_closed(self):
        with self.assertRaisesRegex(ValueError, "only the isolated database shard"):
            runner.run_lab(Path("/pg"), {}, "ci-postgres")
        result, _, seen = self.simulate_lab(scope="ci-postgres", parallel=True, forks=4)
        self.assertEqual(result, 0)
        args = next(a for a, _ in seen if Path(a[0]).name == "mvnw")
        self.assertIn("-Dmrr.ci.forks=4", args)
        self.assertEqual(args[-4:], ["clean", "test-compile", "failsafe:integration-test", "failsafe:verify"])
        self.assertEqual(sum("stop" in a for a, _ in seen), 5)
        result, _, _ = self.simulate_lab(scope="ci-postgres", parallel=True, forks=4, report_problems=["missing report"])
        self.assertNotEqual(result, 0)

    def test_extra_forks_are_bounded_and_require_explicit_parallel_mode(self):
        for parallel, forks in [(False, 4), (True, 1), (True, 5)]:
            with self.assertRaises(ValueError):
                runner.run_lab(Path("/pg"), {}, "all", parallel=parallel, forks=forks)
        self.assertTrue({"DataQualitySamplePostgresqlIT", "LogMapperIT"} <= runner.expected_integrations("all"))

    def test_wrong_second_instance_stops_both_before_maven(self):
        _, _, seen = self.simulate_lab(scope="all", matching_cluster="first-only")
        self.assertEqual(sum("stop" in args for args, _ in seen), 2)
        self.assertEqual(sum(Path(args[0]).name == "createdb" for args, _ in seen), 1)
        self.assertFalse(any(Path(args[0]).name == "mvnw" for args, _ in seen))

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
                    f'failures="{failures}" skipped="{skipped}" errors="{errors}">'
                    '<testcase name="probe" classname="example.ArchiveIdentityShadowExperiment"/></testsuite>',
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
