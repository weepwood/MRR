from pathlib import Path
import json
import subprocess
import tempfile
import unittest
from unittest.mock import Mock

from scripts import smoke_dev
from scripts.ci_gate import classify_paths

ROOT = Path(__file__).resolve().parents[2]


class ContainerSecurityTest(unittest.TestCase):
    def test_compose_variants_use_patched_postgres(self):
        for name in ('docker-compose.yml', 'docker-compose.backend-dev.yml'):
            self.assertIn('dockerfile: backend-repo/Dockerfile.postgres', (ROOT / name).read_text())
        self.assertIn('RUN apk upgrade --no-cache', (ROOT / 'backend-repo/Dockerfile.postgres').read_text())
        self.assertIn('RUN apk upgrade --no-cache', (ROOT / 'frontend-fantastic-admin/Dockerfile').read_text().split('FROM nginx:')[1])

    def test_both_backend_runtime_stages_upgrade_before_dropping_privileges(self):
        for name in ('Dockerfile', 'Dockerfile.dev'):
            with self.subTest(name=name):
                source = (ROOT / 'backend-repo' / name).read_text()
                runtime = source.rsplit('FROM eclipse-temurin:21-jre', 1)[1]
                before_user, sep, _ = runtime.partition('USER appuser')
                self.assertTrue(sep)
                self.assertIn('apt-get -o APT::Update::Error-Mode=any update', before_user)
                self.assertIn('apt-get -y --no-install-recommends upgrade', before_user)
                self.assertIn('rm -rf /var/lib/apt/lists/*', before_user)

    def test_security_inputs_select_development_gate(self):
        for path in ('backend-repo/Dockerfile.postgres', 'docker-compose.backend-dev.yml', 'scripts/tests/test_container_security.py'):
            with self.subTest(path=path):
                self.assertTrue(classify_paths([path])['development'])

    def test_scans_exact_running_images_and_propagates_failure(self):
        images = ['sha256:' + c * 64 for c in 'abc']
        containers = [c * 64 for c in 'def']
        for fail in (False, True):
            capture = Mock(side_effect=[v for pair in zip(containers, images) for v in pair])
            def scan(args):
                image = args[-1]
                if fail and image == images[0]:
                    raise subprocess.CalledProcessError(1, 'trivy')
                Path(args[args.index('--output') + 1]).write_text(json.dumps({
                    'ArtifactType': 'container_image', 'Metadata': {'ImageID': image, 'OS': {'Family': 'alpine'}},
                    'Results': [{'Class': 'os-pkgs', 'Packages': [{'Name': 'busybox'}]}]}))
            run = Mock(side_effect=scan)
            with tempfile.TemporaryDirectory() as directory:
                if fail:
                    with self.assertRaisesRegex(RuntimeError, 'postgres'):
                        smoke_dev.scan_running_images('trivy', ['docker', 'compose'], capture, run, Path(directory))
                else:
                    smoke_dev.scan_running_images('trivy', ['docker', 'compose'], capture, run, Path(directory))
                self.assertEqual(3, run.call_count)
                for call, image in zip(run.call_args_list, images):
                    args = call.args[0]
                    self.assertEqual(image, args[-1])
                    self.assertEqual('docker', args[args.index('--image-src') + 1])
                    self.assertIn('--list-all-pkgs', args)
                    self.assertNotIn('--ignore-unfixed', args)

    def test_refuses_missing_or_ambiguous_container_identity(self):
        for value in ('', 'a\nb', 'not-an-id'):
            run = Mock()
            with tempfile.TemporaryDirectory() as directory, self.assertRaises(RuntimeError):
                smoke_dev.scan_running_images('trivy', ['docker', 'compose'], Mock(return_value=value), run, Path(directory))
            run.assert_not_called()

    def test_refuses_invalid_image_identity(self):
        for value in ('postgres:16-alpine', '', 'sha256:abcd'):
            run = Mock()
            capture = Mock(side_effect=['a' * 64, value] * 3)
            with tempfile.TemporaryDirectory() as directory, self.assertRaises(RuntimeError):
                smoke_dev.scan_running_images('trivy', ['docker', 'compose'], capture, run, Path(directory))
            run.assert_not_called()

    def test_workflow_calls_scanner_in_required_development_job(self):
        workflow = (ROOT / '.github/workflows/quality-gate.yml').read_text()
        job = workflow.split('\n  development:\n', 1)[1].split('\n  e2e:\n', 1)[0]
        self.assertIn('uses: ./.github/workflows/development-container-security.yml', job)
        self.assertIn('development, e2e', workflow)
        reusable = (ROOT / '.github/workflows/development-container-security.yml').read_text()
        self.assertIn('sha256sum -c', reusable)
        self.assertIn('python -m scripts.smoke_dev --trivy', reusable)
        self.assertNotIn('continue-on-error', reusable)

    def test_report_rejects_empty_wrong_image_or_high_findings(self):
        image = 'sha256:' + 'a' * 64
        good = {'ArtifactType': 'container_image', 'Metadata': {'ImageID': image, 'OS': {'Family': 'alpine', 'Name': '3.24'}},
                'Results': [{'Class': 'os-pkgs', 'Packages': [{'Name': 'busybox'}], 'Vulnerabilities': []}]}
        self.assertEqual(0, smoke_dev.validate_scan_report(good, image))
        for bad in ({}, good | {'Metadata': {'ImageID': 'wrong'}}, good | {'Results': []},
                    good | {'Results': [{'Class': 'os-pkgs', 'Packages': []}]}):
            with self.assertRaises(ValueError):
                smoke_dev.validate_scan_report(bad, image)
        bad = good | {'Results': [{'Class': 'os-pkgs', 'Packages': [{'Name': 'busybox'}],
                                   'Vulnerabilities': [{'Severity': 'HIGH'}]}]}
        self.assertEqual(1, smoke_dev.validate_scan_report(bad, image))
        for invalid in ([{}], {'Severity': 'HIGH'}, None, [{'Severity': 'high'}]):
            malformed = good | {'Results': [good['Results'][0] | {'Vulnerabilities': invalid}]}
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                smoke_dev.validate_scan_report(malformed, image)

    def test_scheduled_scan_reuses_required_development_gate(self):
        workflow = (ROOT / '.github/workflows/development-container-security.yml').read_text()
        self.assertIn('schedule:', workflow)
        self.assertIn('workflow_call:', workflow)
        self.assertIn('if: always()', workflow)
        self.assertTrue(classify_paths(['.github/workflows/development-container-security.yml'])['development'])
