import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

from scripts.local_backend_verify import clean_environment
from scripts.local_cache import cache_environment, postgres_temp_parent
from scripts.run_live_e2e import isolated_environment


class LocalCacheTest(unittest.TestCase):
    def test_unconfigured_keeps_defaults(self):
        with patch("scripts.local_cache._workspace_cache", return_value=None), patch.dict(os.environ, {}, clear=True):
            self.assertEqual(cache_environment(), {})
            self.assertEqual(postgres_temp_parent(), Path("/tmp"))

    @unittest.skipUnless(os.name == "posix" and shutil.which("bash"), "Bash fixtures")
    def test_neighbouring_checkout_does_not_inherit_workspace(self):
        helper = Path("mrr-db/diagnostics/tests/local-tmp.sh")
        with tempfile.TemporaryDirectory() as folder:
            home = Path(folder)
            (home / ".mrr-local").touch()
            (home / "Source").mkdir()
            other = home / "other checkout"
            dest = other / helper
            dest.parent.mkdir(parents=True)
            shutil.copyfile(Path(__file__).resolve().parents[2] / helper, dest)
            env = {"PATH": os.environ["PATH"], "TMPDIR": "/tmp"}
            with patch("scripts.local_cache.__file__", str(other / "scripts/local_cache.py")), \
                    patch.dict(os.environ, env, clear=True):
                self.assertEqual(cache_environment(), {})
            result = subprocess.check_output(
                ["bash", "-ec", 'source "$1"; printf "%s" "$TMPDIR"', "--", str(dest)],
                text=True, env=env,
            )
            self.assertEqual(result, env["TMPDIR"])

    @unittest.skipUnless(os.name == "posix", "Local POSIX path overrides")
    def test_only_reconstructed_options_reach_children(self):
        with tempfile.TemporaryDirectory(dir=postgres_temp_parent()) as folder:
            root = Path(folder).resolve()
            (root / "tmp").mkdir()
            with patch.dict(os.environ, {
                "MRR_CACHE_ROOT": str(root), "MAVEN_OPTS": "untrusted",
                "JDK_JAVA_OPTIONS": "untrusted", "JAVA_TOOL_OPTIONS": "untrusted",
                "npm_config_registry": "untrusted", "SPRING_DATASOURCE_URL": "untrusted",
            }, clear=True):
                for env in (isolated_environment(), clean_environment(Path("/java"))):
                    self.assertNotIn("untrusted", env.values())
                    self.assertEqual(env["TMPDIR"], str(root / "tmp"))
                    self.assertEqual(env["JDK_JAVA_OPTIONS"], f"-Djava.io.tmpdir={root}/tmp")
                    self.assertEqual(env["MAVEN_OPTS"], f"-Dmaven.repo.local={root}/maven/repository")
                    self.assertEqual(env["npm_config_store_dir"], str(root / "pnpm/store"))
                    self.assertEqual(env["pnpm_config_store_dir"], str(root / "pnpm/store"))
                    self.assertEqual(env["PLAYWRIGHT_BROWSERS_PATH"], str(root / "playwright"))

    @unittest.skipUnless(os.name == "posix", "Local POSIX path overrides")
    def test_local_workspace_without_shell_and_legacy_environment(self):
        with tempfile.TemporaryDirectory(dir=postgres_temp_parent()) as folder:
            home = Path(folder).resolve()
            source = home / "Source"
            (home / "Cache/tmp").mkdir(parents=True)
            (home / ".mrr-local").touch()
            with patch("scripts.local_cache.__file__", str(source / "scripts/local_cache.py")):
                for env in ({}, {"MRR_CACHE_ROOT": str(home) + "-Cache"}):
                    with self.subTest(env=env), patch.dict(os.environ, env, clear=True):
                        self.assertEqual(cache_environment()["TMPDIR"], str(home / "Cache/tmp"))
                        os.environ.update(SPRING_DATASOURCE_URL="production", JWT_SECRET_KEY="production",
                                          SPRING_CONFIG_IMPORT="production", OSS_ACCESS_KEY_ID="production")
                        self.assertEqual(isolated_environment()["GOMODCACHE"], str(home / "Cache/go/mods"))
                        self.assertNotIn("production", isolated_environment().values())
                        self.assertEqual(cache_environment()["MRR_WORK"], str(home / "Cache/work"))
                with patch.dict(os.environ, {}, clear=True):
                    (home / "Cache/tmp").rmdir()
                    with self.assertRaises(ValueError):
                        cache_environment()
                    (home / "Cache").rmdir()
                    (home / "Cache").symlink_to(home)
                    with self.assertRaises(ValueError):
                        cache_environment()

    @unittest.skipUnless(os.name == "posix", "Local POSIX path overrides")
    def test_short_socket_parent_and_length_guard(self):
        root = Path("/cache/mrr")
        with patch("scripts.local_cache._root", return_value=root):
            self.assertEqual(postgres_temp_parent(), root / "tmp")
        with patch("scripts.local_cache._root", return_value=root / ("a" * 80)):
            with self.assertRaisesRegex(ValueError, "too long"):
                postgres_temp_parent()

    @unittest.skipUnless(os.name == "posix", "Local POSIX path overrides")
    def test_invalid_paths_never_become_command_options(self):
        for value in ("relative", "/tmp/../root", "/tmp -Dother=value", "/tmp/$(cmd)", "/"):
            with self.subTest(value=value), patch.dict(os.environ, {"MRR_CACHE_ROOT": value}):
                with self.assertRaises(ValueError):
                    cache_environment()
