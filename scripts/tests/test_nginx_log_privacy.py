import json
import re
import shutil
import socket
import subprocess
import tempfile
import threading
import time
import unittest
import urllib.error
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEMO = ROOT / 'frontend-fantastic-admin/nginx.conf'
CONFIG = ROOT / 'deploy/windows/templates/nginx.conf'


class NginxLogPrivacyTest(unittest.TestCase):
    def setUp(self):
        self.config = CONFIG.read_text(encoding='utf-8')

    def fragments(self):
        mapping = re.search(r'map \$uri \$mrr_log_route \{[^}]+\}', self.config)
        self.assertIsNotNone(mapping, '入口日志必须有独立的安全路由分类')
        formats = []
        for name in ('main', 'audit_json'):
            match = re.search(r'log_format ' + name + r'\b[\s\S]*?;', self.config)
            self.assertIsNotNone(match)
            formats.append(match.group())
        return mapping.group(), formats

    def test_log_formats_never_write_raw_request_path(self):
        mapping, formats = self.fragments()
        self.assertIn('default "[route omitted]";', mapping)
        # 分类结果不得插值或使用正则捕获值。
        for line in mapping.splitlines()[1:-1]:
            output = re.search(r'"([^"]*)";\s*$', line)
            self.assertIsNotNone(output, '每个分类必须使用固定引号字面量')
            self.assertNotIn('$', output.group(1))
        for fmt in formats:
            self.assertIn('$mrr_log_route', fmt)
            self.assertNotRegex(fmt, r'\$(?:http_\w+|remote_user)\b')
            self.assertNotRegex(fmt, r'\$(?:uri|request_uri|request|args|query_string|http_referer)\b')

    def test_proxy_logging_policy_is_explicit(self):
        self.assertRegex(self.config, r'http\s*\{\s*(?:#[^\n]*\n\s*)*error_log [^;]+ emerg;')
        demo = DEMO.read_text(encoding='utf-8')
        self.assertIn('access_log /dev/stdout mrr_safe;', demo)
        self.assertIn('error_log stderr emerg;', demo)
        self.assertNotRegex(re.search('log_format mrr_safe[^;]+;', demo).group(), r'\$(?:http_|uri|request\b|request_uri|args)')

    @unittest.skipUnless(shutil.which('nginx'), '需要本机 Nginx 运行时')
    def test_failed_proxy_keeps_status_without_request_details(self):
        for demo in (False, True):
            with self.subTest(demo=demo):
                self.check_proxy_failure(demo)

    def check_proxy_failure(self, demo):
        with tempfile.TemporaryDirectory() as directory, socket.socket() as upstream:
            root = Path(directory)
            for path in ('logs/nginx', 'runtime/nginx/conf', 'config/nginx', 'state'):
                (root / path).mkdir(parents=True)
            (root / 'runtime/nginx/conf/mime.types').touch()
            includes = root / 'config/nginx'
            for name in ('proxy.inc', 'security-headers.inc'):
                shutil.copy(CONFIG.parent / name, includes)
            for name in ('maintenance.inc', 'frontend-mode.inc'):
                (includes / name).touch()
            # Local upstream closes without an HTTP response.
            upstream.bind(('127.0.0.1', 0))
            upstream.listen()
            upstream.settimeout(5)

            def disconnect():
                with upstream.accept()[0] as connection:
                    connection.settimeout(2)
                    connection.recv(4096)

            with socket.socket() as listener:
                listener.bind(('127.0.0.1', 0))
                port = listener.getsockname()[1]
            logs = root / 'logs/nginx'
            if demo:
                template = DEMO.read_text(encoding='utf-8')
                template = template.replace('/dev/stdout', str(logs / 'access.log'))
                template = template.replace('error_log stderr', f'error_log {logs}/error.log')
                rendered = (f'pid {root}/nginx.pid; error_log {logs}/error.log warn; events {{}} '
                            f'http {{ access_log {logs}/access.log combined; {template} }}')
                backend = 'backend:18045'
            else:
                rendered = self.config.replace('{{MRR_URI_ROOT}}', root.as_posix())
                backend = '127.0.0.1:18045'
            self.assertIn(f'server {backend};', rendered)
            rendered = rendered.replace(backend, f'127.0.0.1:{upstream.getsockname()[1]}')
            rendered, count = re.subn(r'listen\s+80\b', f'listen 127.0.0.1:{port}', rendered)
            self.assertEqual(count, 1)
            config = root / 'nginx.conf'
            config.write_text(rendered, encoding='utf-8')
            command = ['nginx', '-p', directory, '-c', str(config)]
            subprocess.run(command + ['-t'], check=True)
            worker = threading.Thread(target=disconnect, daemon=True)
            worker.start()
            process = subprocess.Popen(command + ['-g', 'daemon off;'])
            try:
                opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
                request = urllib.request.Request(
                    f'http://127.0.0.1:{port}/api/v1/search/getBAHByID/synthetic-id?ticket=synthetic-ticket',
                    headers={'Referer': 'https://example.invalid/synthetic-ref'})
                for _ in range(50):
                    try:
                        with opener.open(request, timeout=10):
                            self.fail('预期代理连接失败')
                    except urllib.error.HTTPError as error:
                        error.close()
                        self.assertEqual(error.code, 502)
                        break
                    except urllib.error.URLError:
                        time.sleep(0.05)
                else:
                    self.fail('隔离 Nginx 未启动')
            finally:
                process.terminate()
                process.wait(timeout=5)
            worker.join(timeout=5)
            names = ['access.log', 'error.log']
            if not demo:
                audit = json.loads((logs / 'access-audit.jsonl').read_text())
                self.assertEqual(audit['status'], 502)
                self.assertEqual(audit['uri'], '/api/v1/search/getBAHByID/[redacted]')
                names.append('access-audit.jsonl')
            self.assertIn(' 502 ', (logs / 'access.log').read_text())
            for name in names:
                self.assertNotIn('synthetic-', (logs / name).read_text(), name)

    @unittest.skipUnless(shutil.which('nginx'), '需要本机 Nginx 运行时')
    def test_normalized_and_unknown_paths_do_not_leak(self):
        mapping, formats = self.fragments()
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with socket.socket() as sock:
                sock.bind(('127.0.0.1', 0))
                port = sock.getsockname()[1]
            config = root / 'nginx.conf'
            config.write_text(
                f'worker_processes 1; pid {root}/nginx.pid; '
                f'error_log {root}/error.log warn; events {{ worker_connections 64; }} '
                f'http {{ {mapping} {" ".join(formats)} '
                f'access_log {root}/access.log main; '
                f'access_log {root}/audit.jsonl audit_json; '
                f'server {{ listen 127.0.0.1:{port}; location / {{ return 200 "ok"; }} }} }}',
                encoding='utf-8',
            )
            command = ['nginx', '-p', directory, '-c', str(config)]
            subprocess.run(command + ['-t'], check=True, capture_output=True)
            process = subprocess.Popen(command + ['-g', 'daemon off;'],
                                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            try:
                base = f'http://127.0.0.1:{port}'
                for _ in range(50):
                    try:
                        with urllib.request.urlopen(base + '/healthz.txt', timeout=1) as response:
                            self.assertEqual(response.status, 200)
                        break
                    except OSError:
                        time.sleep(0.05)
                else:
                    self.fail('隔离 Nginx 未启动')
                for route in (
                    '/api/v1/search/getBAHByID/synthetic-marker',
                    '/idcard/synthetic-marker',
                    '/api/v1/img/synthetic-marker',
                    '/unknown/synthetic-marker',
                    '/api/v1/search/getBAHByEncryptIDLegacy?EncryptID=synthetic-secret',
                    '/api/v1/search/getBAHByEncryptID?EncryptID=synthetic-secret',
                    '/api/v1/patients/idcard/synthetic-marker',
                    '/api/v1/external/archive/logout',
                    '/api/v1/search/getBAHByID/synthetic%2Dmarker?ticket=synthetic-secret',
                ):
                    request = urllib.request.Request(base + route, headers={
                        'X-Forwarded-For': 'synthetic-forwarded',
                        'User-Agent': 'synthetic-agent',
                        'Origin': 'https://synthetic-origin.invalid',
                    })
                    with urllib.request.urlopen(request, timeout=2) as response:
                        self.assertEqual(response.status, 200)
            finally:
                process.terminate()
                process.wait(timeout=5)
            access = (root / 'access.log').read_text(encoding='utf-8')
            audit = (root / 'audit.jsonl').read_text(encoding='utf-8')
            for log in (access, audit):
                self.assertNotIn('synthetic-marker', log)
                self.assertNotIn('synthetic-secret', log)
                for marker in ('synthetic-forwarded', 'synthetic-agent', 'synthetic-origin'):
                    self.assertNotIn(marker, log)
                self.assertIn('/healthz.txt', log)
                self.assertEqual(len(log.splitlines()), 10)
            rows = [json.loads(line) for line in audit.splitlines()]
            self.assertEqual(rows[1]['uri'], '/api/v1/search/getBAHByID/[redacted]')
            self.assertEqual(rows[2]['uri'], '/idcard/[redacted]')
            self.assertEqual([row['uri'] for row in rows[5:9]], [
                '/api/v1/search/getBAHByEncryptIDLegacy', '/api/v1/search/getBAHByEncryptID',
                '/api/v1/patients/idcard/[redacted]', '/api/v1/external/archive/logout',
            ])
            self.assertEqual(rows[4]['uri'], '[route omitted]')


if __name__ == '__main__':
    unittest.main()
