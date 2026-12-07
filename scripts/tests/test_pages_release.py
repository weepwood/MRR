"""Pages admission and workflow contracts for versioned public demos."""
from pathlib import Path
import io
import json
from urllib.error import URLError
import unittest
from unittest.mock import patch

from scripts.pages_release import resolve_release, verify_identity, verify_public

ROOT = Path(__file__).resolve().parents[2]
SHA = 'a' * 40
RELEASE = {'tag_name': 'v1.2.3', 'draft': False, 'prerelease': False, 'published_at': '2026-12-07T00:00:00Z'}


class PagesReleaseTest(unittest.TestCase):
    @patch('scripts.pages_release.tag_commit', return_value=SHA)
    @patch('scripts.pages_release.gh_json', return_value=RELEASE)
    def test_latest_published_tag_resolves_exact_sha(self, api, tag):
        self.assertEqual(resolve_release('owner/repo', SHA), ('1.2.3', SHA))
        api.assert_called_once_with('repos/owner/repo/releases/latest')
        tag.assert_called_once_with('owner/repo', '1.2.3')
        self.assertEqual(resolve_release('owner/repo', ''), ('1.2.3', SHA))

    @patch('scripts.pages_release.tag_commit', return_value=SHA)
    @patch('scripts.pages_release.gh_json', return_value=RELEASE)
    def test_rejects_stale_or_unrelated_source(self, api, tag):
        with self.assertRaises(ValueError):
            resolve_release('owner/repo', 'b' * 40)
        tag.return_value = None
        with self.assertRaises(ValueError):
            resolve_release('owner/repo', '')

    @patch('scripts.pages_release.gh_json')
    def test_rejects_unpublished_nonstable_or_invalid_release(self, api):
        for changes in ({'draft': True}, {'prerelease': True}, {'published_at': None},
                        {'tag_name': 'v1.2.3-rc.1'}, {'tag_name': 'main'}):
            with self.subTest(changes=changes):
                api.return_value = RELEASE | changes
                with self.assertRaises(ValueError):
                    resolve_release('owner/repo', '')

    def test_live_identity_rejects_stale_version_or_sha(self):
        verify_identity({'version': '1.2.3', 'source_sha': SHA, 'mode': 'mock'}, '1.2.3', SHA)
        for body in ({'version': '1.2.2', 'source_sha': SHA, 'mode': 'mock'},
                     {'version': '1.2.3', 'source_sha': 'b' * 40, 'mode': 'mock'},
                     {'version': '1.2.3', 'source_sha': SHA, 'mode': 'production'}, {}):
            with self.subTest(body=body), self.assertRaises(ValueError):
                verify_identity(body, '1.2.3', SHA)

    @patch('scripts.pages_release.time.sleep')
    @patch('scripts.pages_release.urlopen')
    def test_public_verification_retries_until_matching_deployment(self, request, sleep):
        stale = {'version': '1.2.2', 'source_sha': 'b' * 40, 'mode': 'mock'}
        correct = {'version': '1.2.3', 'source_sha': SHA, 'mode': 'mock'}
        request.side_effect = [URLError('not ready'), io.BytesIO(json.dumps(stale).encode()),
                               io.BytesIO(json.dumps(correct).encode())]
        verify_public('https://owner.github.io/repo/', '1.2.3', SHA)
        self.assertEqual(request.call_count, 3)
        self.assertEqual(sleep.call_count, 2)
        self.assertIn('build-info.json?sha=', request.call_args.args[0].full_url)

    @patch('scripts.pages_release.time.sleep')
    @patch('scripts.pages_release.urlopen')
    def test_public_verification_fails_if_identity_never_matches(self, request, sleep):
        request.side_effect = [io.BytesIO(b'{}') for _ in range(12)]
        with self.assertRaises(ValueError):
            verify_public('https://owner.github.io/repo/', '1.2.3', SHA)
        self.assertEqual(request.call_count, 12)
        self.assertEqual(sleep.call_count, 11)

    def test_release_drives_pages_and_no_main_push_deploys(self):
        pages = (ROOT / '.github/workflows/deploy-pages-demo.yml').read_text()
        trigger = pages.split('concurrency:', 1)[0]
        self.assertNotIn('\n  push:', trigger)
        self.assertIn('workflow_call:', trigger)
        self.assertIn('workflow_dispatch:', trigger)
        self.assertIn('needs.build.result == \'success\'', pages)
        self.assertIn('github.ref == \'refs/heads/main\'', pages)
        self.assertIn('scripts.pages_release verify', pages)
        self.assertIn('needs.scope.outputs.source_sha || github.sha', pages)
        release = (ROOT / '.github/workflows/release-on-version-bump.yml').read_text()
        job = release.split('\n  pages:', 1)[1].split('\n  summary:', 1)[0]
        self.assertIn('needs: publish', job)
        self.assertIn('inputs.dry_run == false', job)
        self.assertIn('needs.publish.result == \'success\'', job)
        self.assertIn('source_sha: ${{ github.sha }}', job)


if __name__ == '__main__':
    unittest.main()
