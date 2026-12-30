"""Build and boot development Compose in a disposable project with synthetic secrets."""
import argparse
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import tempfile

from scripts.run_live_e2e import isolated_environment, free_port
from scripts.dev import http_status

ROOT = Path(__file__).resolve().parents[1]


def source_revision(value: str) -> str:
    if not re.fullmatch('[0-9a-f]{40}', value):
        raise ValueError('A full source commit SHA is required.')
    return value


def validate_scan_report(report, image):
    if report.get('ArtifactType') != 'container_image' or report.get('Metadata', {}).get('ImageID') != image:
        raise ValueError('Scan report does not identify the running image.')
    if not report.get('Metadata', {}).get('OS', {}).get('Family'):
        raise ValueError('Scan report has no recognized operating system.')
    results = [r for r in report.get('Results', []) if r.get('Class') == 'os-pkgs']
    if not results or not all(r.get('Packages') for r in results):
        raise ValueError('Scan report has no OS package inventory.')
    count = 0
    for result in results:
        packages = result['Packages']
        if not isinstance(packages, list) or not all(isinstance(pkg, dict) and pkg.get('Name') for pkg in packages):
            raise ValueError('Invalid OS package inventory.')
        findings = result.get('Vulnerabilities', [])
        if not isinstance(findings, list):
            raise ValueError('Invalid OS vulnerability list.')
        for finding in findings:
            severity = finding.get('Severity') if isinstance(finding, dict) else None
            if severity not in ('UNKNOWN', 'LOW', 'MEDIUM', 'HIGH', 'CRITICAL'):
                raise ValueError('Invalid OS vulnerability severity.')
            count += severity in ('HIGH', 'CRITICAL')
    return count


def scan_running_images(scanner, compose_command, capture, run, reports):
    # Scan all running images, then fail closed; preserve reports even when findings exist.
    failures = []
    for service in ('postgres', 'backend', 'frontend'):
        try:
            container = capture(compose_command + ['ps', '-q', service]).strip()
            if not re.fullmatch(r'[0-9a-f]{64}', container):
                raise ValueError('Expected one container ID.')
            image = capture(['docker', 'inspect', '--type', 'container', '--format', '{{.Image}}', container]).strip()
            if not re.fullmatch(r'sha256:[0-9a-f]{64}', image):
                raise ValueError('Expected an immutable image ID.')
            print(f'Scanning {service}: {image}', flush=True)
            report_path = reports / f'{service}.json'
            report_path.unlink(missing_ok=True)
            run([scanner, 'image', '--image-src', 'docker', '--scanners', 'vuln',
                 '--pkg-types', 'os', '--severity', 'UNKNOWN,LOW,MEDIUM,HIGH,CRITICAL',
                 '--ignorefile', '', '--list-all-pkgs', '--exit-code', '0', '--exit-on-eol', '1',
                 '--format', 'json', '--output', str(report_path), '--timeout', '5m', image])
            count = validate_scan_report(json.loads(report_path.read_text(encoding='utf-8')), image)
            print(f'{service}: {count} high/critical OS findings', flush=True)
            if count:
                failures.append(f'{service}: {count} high/critical findings')
        except (OSError, ValueError, TypeError, AttributeError, subprocess.SubprocessError) as exc:
            failures.append(f'{service}: {type(exc).__name__}')
    if failures:
        raise RuntimeError('Container security checks failed: ' + '; '.join(failures))


def smoke(trivy=None, reports=None):
    revision = source_revision(subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT, text=True).strip())
    project = 'mrr-smoke-' + secrets.token_hex(6)
    app_port, web_port, db_port = free_port(), free_port(), free_port()
    if len({app_port, web_port, db_port}) != 3:
        raise RuntimeError('Could not allocate distinct smoke ports.')
    env = isolated_environment() | {'POSTGRES_PASSWORD': secrets.token_hex(24),
        'JWT_SECRET_KEY': secrets.token_hex(32), 'AES_SECRET_KEY': secrets.token_hex(16),
        'MRR_GIT_COMMIT': revision, 'MRR_APP_PORT': str(app_port),
        'MRR_WEB_PORT': str(web_port), 'MRR_POSTGRES_PORT': str(db_port)}
    # Explicitly ignore local .env files; only synthetic per-run values enter this project.
    empty = tempfile.NamedTemporaryFile(prefix='mrr-smoke-', suffix='.env', delete=False, dir=env.get('TMPDIR'))
    empty.close()
    command = ['docker', 'compose', '--project-name', project, '--env-file', empty.name,
               '-f', str(ROOT / 'docker-compose.yml')]

    def compose(*args):
        subprocess.run(command + list(args), cwd=ROOT, env=env, check=True, timeout=1200)

    try:
        if trivy:
            compose('build', '--pull', '--no-cache')
        else:
            compose('build')
        compose('up', '-d', '--wait', '--wait-timeout', '180')
        for port in (app_port, web_port):
            if http_status(f'http://127.0.0.1:{port}/login') != 200:
                raise RuntimeError('Development login page is unavailable.')
            if http_status(f'http://127.0.0.1:{port}/api/v1/auth/me') != 401:
                raise RuntimeError('Unauthenticated request was not rejected with 401.')
        print('Development Compose: healthy, application/proxy HTTP 200, unauthenticated API 401.')
        if trivy:
            def capture(args):
                return subprocess.check_output(args, cwd=ROOT, env=env, text=True, timeout=30)

            def scan(args):
                subprocess.run(args, cwd=ROOT, env=isolated_environment(), check=True, timeout=330)

            if reports is None:
                raise ValueError('A fresh scan report directory is required.')
            reports.mkdir(parents=True, exist_ok=False)
            scan_running_images(trivy, command, capture, scan, reports)
    finally:
        # Project is unpredictable, created in this call, and never supplied by the caller.
        try:
            compose('down', '--volumes', '--remove-orphans', '--rmi', 'local')
        finally:
            Path(empty.name).unlink(missing_ok=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(__doc__)
    parser.add_argument('--trivy', help='Path to verified Trivy executable; scan running development images.')
    parser.add_argument('--reports', type=Path, help='New directory for JSON scan evidence.')
    args = parser.parse_args()
    if bool(args.trivy) != bool(args.reports):
        parser.error('--trivy and --reports must be supplied together')
    smoke(args.trivy, args.reports.resolve() if args.reports else None)
