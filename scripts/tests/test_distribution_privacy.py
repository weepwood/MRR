import re
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
BACKEND = ROOT / 'backend-repo/src/main'


class DistributionPrivacyTest(unittest.TestCase):
    def test_mac_profile_inherits_environment_settings(self):
        resources = BACKEND / 'resources'
        profile = (resources / 'application-mac.properties').read_text(encoding='utf-8')
        defaults = (resources / 'application.properties').read_text(encoding='utf-8')
        for key, variable in {
            'image.url': 'IMAGE_URL',
            'image.username': 'IMAGE_USERNAME',
            'image.password': 'IMAGE_PASSWORD',
            'image.basePath': 'IMAGE_BASE_PATH',
            'spring.datasource.password': 'SPRING_DATASOURCE_PASSWORD',
        }.items():
            self.assertNotRegex(profile, rf'(?m)^\s*{re.escape(key)}\s*[:=]')
            self.assertRegex(defaults, rf'(?m)^{re.escape(key)}=\$\{{{variable}:?\}}$')

    def test_local_profiles_stay_out_of_docker_contexts(self):
        for path in (ROOT / '.dockerignore', ROOT / 'backend-repo/.dockerignore'):
            rules = path.read_text(encoding='utf-8').splitlines()
            for profile in ('mac', 'local'):
                for suffix in ('properties', 'yaml', 'yml'):
                    self.assertIn(f'**/application-{profile}.{suffix}', rules, str(path))

    def test_manual_does_not_publish_machine_paths_or_repository_activity_links(self):
        for path in (ROOT / 'vitepress-doc/user-guide').rglob('*.md'):
            text = path.read_text(encoding='utf-8')
            with self.subTest(page=path.name):
                for pattern in (r'/(?:Volumes|Users)/[^/\s]+/', r'https?://github\.com/[^/]+/[^/]+/(?:issues|pull|commit)/'):
                    if re.search(pattern, text):
                        self.fail(f'Private reference in {path.name}')

    def test_documentation_keeps_workstation_paths_out(self):
        # Cover plain paths and backslashes escaped in JSON examples.
        pattern = re.compile(r'/(?:Users|Volumes)/[^/\s]+/|(?i:\b[a-z]:[\\/]+(?:Users|Project)[\\/]+)')
        for directory in ('docs', 'vitepress-doc', 'backend-repo/docs', 'monitoring'):
            for path in (ROOT / directory).rglob('*.md'):
                if any(part.startswith('.') or part == 'node_modules' for part in path.relative_to(ROOT).parts):
                    continue
                if pattern.search(path.read_text(encoding='utf-8')):
                    self.fail(f'Workstation path in {path.relative_to(ROOT)}')
