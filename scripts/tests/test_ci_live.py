import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

from scripts.ci_build_scope import needs_release_build

ROOT = Path(__file__).resolve().parents[2]


@unittest.skipUnless(os.name == 'posix' and shutil.which('bash'), 'requires bash')
class LiveCandidateTest(unittest.TestCase):
    def simulate(self, full='true', cache='', fail=''):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / 'frontend-fantastic-admin').mkdir()
            for site in ('user', 'internal'):
                folder = root / f'vitepress-doc/.vitepress/dist-{site}'
                folder.mkdir(parents=True)
                (folder / 'version').write_text('v1.2.5' if fail != site else 'stale')
            for name in ('pnpm', 'npm', 'live'):
                fake = root / name
                fake.write_text("""#!/usr/bin/env bash
name=${0##*/}
echo "$name $*" >> "$RUNNER_TEMP/log"
if [[ "$name" == npm ]]; then
  [[ "$GITHUB_TOKEN" == docs && "$MRR_CHANGELOG_GITHUB" == true ]] || exit 3
elif [[ -n "$GITHUB_TOKEN" ]]; then
  exit 4
fi
[[ -z "$FAIL" || "$name $*" != *"$FAIL"* ]]
""")
                fake.chmod(0o755)
            env = dict(os.environ, PATH=f"{tmp}:{os.environ['PATH']}", RUNNER_TEMP=tmp,
                       FULL=full, BROWSER_CACHE_HIT=cache, PRODUCT_VERSION='1.2.5',
                       GITHUB_TOKEN='docs', FAIL=fail)
            result = subprocess.run(['bash', str(ROOT / 'scripts/ci_verify_live.sh'), 'live', '--embedded'],
                                    env=env, cwd=root, capture_output=True, text=True, timeout=10)
            log = (root / 'log').read_text()
            self.assertEqual(result.returncode == 0, not fail, result.stderr + result.stdout + log)
            return log

    def test_live_only_cache_hit(self):
        self.assertEqual(self.simulate('false', 'true').splitlines(), [
            'pnpm exec playwright install-deps chromium',
            'pnpm exec playwright install --only-shell chromium', 'live --embedded'])

    def test_full_candidate(self):
        self.assertTrue(needs_release_build(['scripts/ci_verify_live.sh']))
        self.assertCountEqual(self.simulate().splitlines(), [
            'pnpm exec playwright install --with-deps --only-shell chromium', 'live --embedded',
            'npm ci', 'npm run docs:changelog:test', 'npm run docs:build'])

    def test_either_failure_blocks_packaging(self):
        for failure in ('npm ci', 'changelog:test', 'docs:build', 'user', 'internal', 'live', 'install'):
            with self.subTest(failure=failure):
                log = self.simulate(fail=failure)
                self.assertIn('npm ci', log)
                self.assertEqual('live --embedded' in log, failure != 'install')
