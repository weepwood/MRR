import gzip
import json
import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

WINDOWS = Path(__file__).resolve().parents[2] / 'deploy/windows'
SOURCE = WINDOWS / 'ExternalAccessCheck.java'
JDK = os.getenv('JAVA_HOME_21_X64') or os.getenv('JAVA_HOME')
JAVA = str(Path(JDK) / 'bin' / ('java.exe' if os.name == 'nt' else 'java')) if JDK else shutil.which('java')
MARKER = 'synthetic-private'


def event(uri, status=200, method='GET'):
    return json.dumps(dict(method=method, uri=uri, status=status, remote_addr='192.0.2.4',
                           time='2026-12-26T08:00:00+08:00', user_agent='-', origin='-')) + '\n'


@unittest.skipUnless(JAVA, 'JDK required')
class ExternalCheckTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name).resolve() / MARKER
        self.logs = self.root / 'logs/nginx'
        self.cfg = self.root / 'config/nginx'
        for folder in (self.logs / 'archive', self.cfg, self.root / 'runtime/nginx/conf', self.root / 'ops/services'):
            folder.mkdir(parents=True)
        for name in ('nginx.conf', 'proxy.inc', 'security-headers.inc', 'frontend-mode-embedded.inc'):
            data = (WINDOWS / 'templates' / name).read_text(encoding='utf-8').replace('{{MRR_URI_ROOT}}', self.root.as_posix())
            (self.cfg / name.replace('-embedded', '')).write_text(data, encoding='utf-8')
        (self.cfg / 'maintenance.inc').write_text('# disabled')
        (self.root / 'runtime/nginx/conf/mime.types').write_text('types { text/plain txt; }')
        (self.root / 'ops/services/mrr-gateway.xml').write_text(
            f'<service><arguments>-p "{self.root / "runtime/nginx"}" -c "{self.cfg / "nginx.conf"}" -g "daemon off;"</arguments></service>')
        self.props = self.root / 'config/application-prod.properties'
        self.props.write_text('mrr.developer-mode.allowed=false\nother=' + MARKER)
        self.audit = self.logs / 'access-audit.jsonl'
        self.audit.write_text(event('/api/v1/search/getBAHByEncryptIDLegacy', 410))
        (self.logs / 'access.log').write_text('192.0.2.4 "GET /api/v1/search/getBAHByEncryptIDLegacy HTTP/1.1" 410\n')
        (self.logs / 'error.log').touch()

    def check_report(self, *extra):
        before = {f: (f.stat().st_size, f.stat().st_mtime_ns) for f in self.root.rglob('*') if f.is_file()}
        run = subprocess.run([JAVA, '--source', '21', str(SOURCE), str(self.root), *extra],
                             capture_output=True, text=True, timeout=25)
        self.assertEqual(run.returncode, 0, run.stderr[:300])
        for secret in (MARKER, '192.0.2.4', str(self.root)):
            self.assertNotIn(secret, run.stdout + run.stderr)
        self.assertEqual(before, {f: (f.stat().st_size, f.stat().st_mtime_ns)
                                  for f in self.root.rglob('*') if f.is_file()})
        return json.loads(run.stdout)

    def test_disk_is_not_runtime_and_access_does_not_double_count(self):
        data = self.check_report()
        self.assertEqual(data['nginxTemplate'], 'MATCH')
        self.assertEqual(data['gatewayArguments'], 'MATCH')
        self.assertEqual(data['liveProcess'], 'UNKNOWN')
        self.assertEqual(data['startupAllowed'], 'OFF')
        self.assertEqual(data['legacyEncryption'], 'DEFAULT_OFF')
        self.assertEqual(data['databaseMode'], 'UNKNOWN')
        self.assertEqual(data['legacyEncrypted_4xx'], 1)
        self.assertEqual(data['privacyLines'], 0)

    def test_archive_sensitive_logs_and_drift(self):
        (self.cfg / 'proxy.inc').write_text('error_log logs/debug.log debug;\nlog_format raw "$request";')
        self.props.write_text('mrr.developer-mode.allowed=true\naes.id-card-query.legacy-encrypt-id-enabled=on')
        (self.logs / 'error.log').write_text('upstream failed, request: "GET /?ticket=' + MARKER + '"')
        (self.logs / 'access.log').write_text('Authorization: Bearer ' + MARKER)
        with gzip.open(self.logs / 'archive/access-audit.jsonl.20261225-032000.gz', 'wt') as out:
            out.write(event('/api/v1/search/getBAHByID/' + MARKER))
            out.write(event('/api/v1/patients/idcard/[redacted]', 403))
            out.write(event('/api/v1/search/getBAHByEncryptID?EncryptID=' + MARKER))
            out.write(event('/api/v1/external/archive/logout', 503, 'POST'))
            out.write(event('/api/v1/search/*'))
        data = self.check_report()
        self.assertEqual(data['nginxTemplate'], 'DRIFT')
        self.assertTrue(data['unsafeLogging'])
        self.assertEqual(data['startupAllowed'], 'ON')
        self.assertEqual(data['legacyEncryption'], 'ON')
        self.assertEqual(data['privacyLines'], 4)
        self.assertEqual(data['searchPath_2xx'], 1)
        self.assertEqual(data['patientPath_4xx'], 1)
        self.assertEqual(data['timestampEncrypted_2xx'], 1)
        self.assertEqual(data['logout_5xx'], 1)
        self.assertEqual(data['ambiguousRoutes'], 1)

    def test_incomplete_evidence_never_passes(self):
        self.audit.write_text('broken ' + MARKER + '\n' + 'x' * 80000 + '\n')
        (self.logs / 'archive/error.log.20261225-032000.gz').write_bytes(b'broken')
        (self.cfg / 'nginx.conf').unlink()
        self.props.write_text('mrr.developer-mode.allowed=${UNRESOLVED}')
        data = self.check_report('--psql', str(self.root / 'missing'))
        self.assertEqual(data['databaseMode'], 'UNKNOWN')
        self.assertEqual(data['startupAllowed'], 'UNKNOWN')
        self.assertEqual(data['nginxTemplate'], 'UNKNOWN')
        self.assertTrue(data['partial'])
        self.assertGreater(data['invalidRows'], 0)
        self.assertEqual(data['auditRows'], 0)

    def test_proxy_cookie_forwarding_is_not_logging_and_malformed_rows_are_not_counted(self):
        self.audit.write_text(event('/api/v1/search/getBAHByID/[redacted]') +
                              event('/api/v1/search/getBAHByID', method='POST') +
                              event('/api/v1/search/getBAHByEncryptIDLegacy', 403).replace('{', '{"status":200,') +
                              event('/api/v1/search/getBAHByEncryptIDLegacy', method='POST'))
        data = self.check_report()
        self.assertFalse(data['unsafeLogging'])
        self.assertEqual(data['auditRows'], 3)
        self.assertEqual(data['privacyLines'], 0)
        self.assertEqual(data['legacyEncrypted_2xx'], 0)
        self.assertEqual(data['legacyEncrypted_4xx'], 0)
        self.assertEqual(data['searchPath_2xx'], 1)
        self.assertEqual(data['invalidRows'], 1)

    def test_unknown_include_and_log_link_are_never_followed(self):
        with (self.cfg / 'nginx.conf').open('a') as config:
            config.write('\ninclude outside/*.conf;\n')
        target = self.root.parent / 'outside'
        target.write_text(event('/api/v1/search/getBAHByEncryptIDLegacy'))
        self.audit.unlink()
        try:
            self.audit.symlink_to(target)
        except OSError:
            self.skipTest('symbolic link creation unavailable')
        data = self.check_report()
        self.assertEqual(data['nginxTemplate'], 'DRIFT')
        self.assertEqual(data['auditRows'], 0)
        self.assertTrue(data['countsIncomplete'])

    @unittest.skipUnless(os.getenv('MRR_CHECK_PG16_BIN'), 'optional isolated PostgreSQL 16 binaries')
    def test_isolated_postgres_read_only_role(self):
        import socket
        from unittest.mock import patch

        binaries = Path(os.environ['MRR_CHECK_PG16_BIN']).resolve()
        self.assertIn(' 16.', subprocess.check_output([binaries / 'postgres', '--version'], text=True))
        env = {key: value for key, value in os.environ.items() if not key.upper().startswith('PG')}
        with tempfile.TemporaryDirectory() as folder, patch.dict(os.environ, env, clear=True):
            cluster = Path(folder) / 'pg'
            with socket.socket() as sock:
                sock.bind(('127.0.0.1', 0))
                port = str(sock.getsockname()[1])
            subprocess.run([binaries / 'initdb', '-D', cluster, '-U', 'fixture_admin', '--auth=trust',
                            '--locale=C', '--encoding=UTF8'], check=True, stdout=subprocess.DEVNULL)
            ctl = [binaries / 'pg_ctl', '-D', cluster, '-w', '-s']
            subprocess.run([*ctl, '-l', Path(folder) / 'server.log', '-o',
                            f"-p {port} -h 127.0.0.1 -k '' -c fsync=off", 'start'], check=True)
            try:
                os.environ.update(PGUSER='fixture_reader', PGDATABASE='postgres', PGPORT=port)
                subprocess.run([binaries / 'psql', '-X', '-w', '-q', '-h', '127.0.0.1', '-U', 'fixture_admin',
                                '-v', 'ON_ERROR_STOP=1', '-c', """
                    CREATE SCHEMA app;
                    CREATE TABLE app.mr_system_settings(setting_key text PRIMARY KEY, setting_value text);
                    INSERT INTO app.mr_system_settings VALUES ('developerModeEnabled','enabled'),
                        ('developerModeApiAccessEnabled','off'), ('developerModeAllowedSources','192.0.2.4');
                    CREATE ROLE fixture_reader LOGIN;
                    GRANT USAGE ON SCHEMA app TO fixture_reader;
                    GRANT SELECT ON app.mr_system_settings TO fixture_reader;
                """], check=True)
                data = self.check_report('--psql', str(binaries / 'psql'))
                self.assertEqual(data['databaseMode'], 'ON')
                self.assertEqual(data['databaseApi'], 'OFF')
                self.assertEqual(data['allowedSources'], 'CONFIGURED')
            finally:
                subprocess.run([*ctl, 'stop', '-m', 'fast'], check=True)

    def test_archives_are_bounded_and_headers_are_not_exported(self):
        for index in range(32):
            name = f'access-audit.jsonl.20261225-0320{index:02}.gz'
            with gzip.open(self.logs / 'archive' / name, 'wt') as out:
                out.write(event('/api/v1/patients/export/excel'))
        self.audit.write_text(event('/api/v1/img/' + MARKER)
                              + event('/api/v1/search/*').replace('"user_agent": "-"', '"user_agent": "synthetic-private"'))
        data = self.check_report()
        self.assertEqual(data['patientExport_2xx'], 31)
        self.assertGreater(data['truncated'], 0)
        self.assertEqual(data['auditPrivacyLines'], 2)
        self.assertEqual(data['firstUtcDay'], '2026-12-26')
        self.assertTrue(data['countsIncomplete'])

    def test_disabled_http_privacy_protection_and_gateway_mismatch(self):
        main = self.cfg / 'nginx.conf'
        main.write_text(main.read_text(encoding='utf-8').replace('error.log emerg;', 'error.log warn;'), encoding='utf-8')
        (self.root / 'ops/services/mrr-gateway.xml').write_text('<service><arguments>-c other</arguments></service>')
        data = self.check_report()
        self.assertTrue(data['unsafeLogging'])
        self.assertEqual(data['gatewayArguments'], 'DRIFT')
        self.assertTrue(data['countsIncomplete'])

    def test_backend_wrapper_overrides_require_review_without_echo(self):
        wrapper = self.root / 'ops/services/mrr-backend.xml'
        wrapper.write_text('<service><arguments>--mrr.developer-mode.allowed=true</arguments>'
                           '<env name="OTHER" value="synthetic-private" /></service>')
        data = self.check_report()
        self.assertEqual(data['startupAllowed'], 'OFF')
        self.assertEqual(data['wrapperOverrides'], 'REVIEW')
        self.assertTrue(data['compatibilityReview'])

    def test_duplicate_process_warn_in_http_does_not_escape_review(self):
        main = self.cfg / 'nginx.conf'
        text = main.read_text(encoding='utf-8')
        warn = next(line for line in text.splitlines() if line.startswith('error_log '))
        main.write_text(text.replace('http {', 'http {\n    ' + warn), encoding='utf-8')
        self.assertTrue(self.check_report()['unsafeLogging'])

    def test_unavailable_pid_and_foreign_process_cannot_prove_active_config(self):
        state = self.root / 'state'
        state.mkdir()
        (state / 'nginx.pid').write_text(str(os.getpid()))
        data = self.check_report()
        self.assertIn(data['liveProcess'], ('MISMATCH', 'UNKNOWN'))
        self.assertTrue(data['partial'])
