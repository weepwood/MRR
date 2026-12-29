import os
from pathlib import Path
import tempfile
import unittest
from unittest.mock import patch

from scripts.local_backend_verify import clean_environment
from scripts.local_cache import cache_environment, postgres_temp_parent
from scripts.run_live_e2e import isolated_environment


class LocalCacheTest(unittest.TestCase):
    def test_unconfigured_keeps_defaults(self):
        with patch.dict(os.environ, {}, clear=True):
            self.assertEqual(cache_environment(), {})
            self.assertEqual(postgres_temp_parent(), Path("/tmp"))

    @unittest.skipUnless(os.name == "posix", "Local POSIX path overrides")
    def test_only_reconstructed_options_reach_children(self):
        with tempfile.TemporaryDirectory() as folder:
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
