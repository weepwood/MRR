import unittest
from pathlib import Path
from unittest.mock import patch

from scripts.engineering_preflight import check_version, resolve_pnpm_command


class EngineeringPreflightTest(unittest.TestCase):
    def test_rejects_wrong_java_and_missing_command(self):
        self.assertFalse(check_version("java", 'openjdk version "17.0.1"')[0])
        self.assertFalse(check_version("java", "")[0])

    def test_accepts_java21_and_supported_node(self):
        self.assertTrue(check_version("java", 'openjdk version "21.0.12"')[0])
        for version in ("v24.15.0", "v24.16.1", "v26.0.0"):
            self.assertTrue(check_version("node", version)[0])
        for version in ("v22.0.0", "v24.14.0", "v25.0.0"):
            self.assertFalse(check_version("node", version)[0])

    def test_requires_pinned_pnpm(self):
        self.assertTrue(check_version("pnpm", "10.33.0")[0])
        self.assertFalse(check_version("pnpm", "10.32.0")[0])


    def test_native_pnpm_is_preferred_if_pin_matches(self):
        with patch('scripts.engineering_preflight.shutil.which', side_effect=lambda name: '/synthetic/' + name), \
             patch('scripts.engineering_preflight.run', return_value='10.33.0') as run:
            self.assertEqual(['/synthetic/pnpm'], resolve_pnpm_command(Path('.')))
            run.assert_called_once_with(['/synthetic/pnpm', '--version'], Path('.'))

    def test_corepack_fallback_requires_correct_pin(self):
        with patch('scripts.engineering_preflight.shutil.which', side_effect=lambda name: '/synthetic/' + name), \
             patch('scripts.engineering_preflight.run', side_effect=['11.15.1', '10.33.0']):
            self.assertEqual(['/synthetic/corepack', 'pnpm'], resolve_pnpm_command(Path('.')))

    def test_wrong_version_is_not_executed(self):
        with patch('scripts.engineering_preflight.shutil.which', side_effect=lambda name: '/synthetic/' + name), \
             patch('scripts.engineering_preflight.run', side_effect=['11.15.1', '10.32.0']):
            self.assertIsNone(resolve_pnpm_command(Path('.')))

    def test_missing_package_managers_are_rejected(self):
        with patch('scripts.engineering_preflight.shutil.which', return_value=None), \
             patch('scripts.engineering_preflight.run') as run:
            self.assertIsNone(resolve_pnpm_command(Path('.')))
            run.assert_not_called()
