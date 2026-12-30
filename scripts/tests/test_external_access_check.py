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
    source_launcher = [JAVA, '--source', '21', str(SOURCE)]

    @classmethod
    def setUpClass(cls):
        # Compile once per suite, still launch a new JVM for every invocation.
        # Exercise the shipping source launcher separately for path and template resolution.
        cls.launcher = cls.source_launcher
        javac = Path(JAVA).with_name('javac.exe' if os.name == 'nt' else 'javac')
        if not javac.is_file():
            return
        classes = tempfile.TemporaryDirectory()
        cls.addClassCleanup(classes.cleanup)
        subprocess.run([javac, '--release', '21', '-proc:none', '-encoding', 'UTF-8',
                        '-d', classes.name, str(SOURCE)], timeout=25, check=True)
        cls.launcher = [JAVA, f'-Djdk.launcher.sourcefile={SOURCE}', '-cp', classes.name, SOURCE.stem]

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

    def check_report(self, *extra, source_launch=False):
        before = {f: (f.stat().st_size, f.stat().st_mtime_ns) for f in self.root.rglob('*') if f.is_file()}
        launcher = self.source_launcher if source_launch else self.launcher
        run = subprocess.run([*launcher, str(self.root), *extra],
                             capture_output=True, text=True, timeout=25)
        self.assertEqual(run.returncode, 0, run.stderr[:300])
        for secret in (MARKER, '192.0.2.4', str(self.root)):
            self.assertNotIn(secret, run.stdout + run.stderr)
        self.assertEqual(before, {f: (f.stat().st_size, f.stat().st_mtime_ns)
                                  for f in self.root.rglob('*') if f.is_file()})
        return json.loads(run.stdout)

    def test_disk_is_not_runtime_and_access_does_not_double_count(self):
        data = self.check_report(source_launch=True)
        compiled = self.check_report()
        for field in ('nginxTemplate', 'gatewayArguments', 'startupAllowed', 'auditRows', 'legacyEncrypted_4xx'):
            self.assertEqual(compiled[field], data[field], field)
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
        # Finder may recreate .DS_Store during the final rmdir. Reuse the strict lab cleanup.
        from scripts.local_backend_verify import _remove_stopped_data
        folder = Path(tempfile.mkdtemp())
        self.addCleanup(_remove_stopped_data, folder)
        with patch.dict(os.environ, env, clear=True):
            cluster = folder / 'pg'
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

    def analyze(self, data, invalid=False):
        directory = self.root.parent
        source = directory / '合成 输入.json'
        text = data if isinstance(data, str) else json.dumps(data, indent=2)
        source.write_text(text, encoding='utf-8-sig')
        before = set(directory.iterdir())
        result = subprocess.run([*self.launcher, '--analyze', str(source), str(directory)],
                                capture_output=True, timeout=20)
        self.assertNotIn(MARKER.encode(), result.stderr + result.stdout)
        self.assertEqual(source.read_text(encoding='utf-8-sig'), text)
        created = set(directory.iterdir()) - before
        if invalid:
            self.assertEqual(result.returncode, 2)
            self.assertFalse(created)
            return
        self.assertEqual(result.returncode, 0, result.stderr[:200])
        self.assertEqual(len(created), 1)
        folder = created.pop()
        self.assertEqual([f.name for f in folder.iterdir()], ['review.md'])
        review = (folder / 'review.md').read_text(encoding='utf-8-sig')
        self.assertNotIn(MARKER, review)
        return review

    def test_review_denied_and_unknown_evidence(self):
        review = self.analyze(self.check_report())
        self.assertIn('中风险', review)
        self.assertIn('仅见拒绝', review)
        self.assertIn('未核实数据库', review)
        self.assertIn('证据不足', review)
        self.assertNotIn('可直接退役', review)
        self.assertIn('保留注销', review)

    def test_review_critical_findings_and_order(self):
        (self.logs / 'error.log').write_text('ticket=' + MARKER)
        self.audit.write_text(event('/api/v1/external/archive/logout', 503, 'POST')
                              + event('/api/v1/search/getBAHByEncryptIDLegacy'))
        self.props.write_text('mrr.developer-mode.allowed=true')
        data = self.check_report()
        data.update(databaseRequested=True, databaseApi='ON', databaseMode='ON', allowedSources='CONFIGURED')
        review = self.analyze(data)
        self.assertIn('高风险', review)
        self.assertIn('注销 5xx 共 1', review)
        self.assertIn('错误日志 1', review)
        self.assertIn('已有 2xx', review)
        self.assertLess(review.index('1. 开发者 API'), review.index('2. 无时间戳'))
        self.assertLess(review.index('3. 迁移旧档案袋'), review.index('4. 关闭档案袋'))
        self.assertIn('暂停退役', review)

    def test_low_requires_complete_and_ambiguous_does_not_pass(self):
        self.audit.write_text(event('/healthz.txt'))
        data = self.check_report()
        data.update(databaseRequested=True, databaseMode='OFF', databaseApi='OFF', allowedSources='EMPTY',
                    wrapperOverrides='NOT_DETECTED', liveProcess='ARGS_MATCH', partial=False)
        review = self.analyze(data)
        self.assertIn('低风险', review)
        self.assertIn('未观察到', review)
        self.assertIn('完整业务周期', review)
        data.update(ambiguousRoutes=1, countsIncomplete=True, partial=True)
        self.assertIn('证据不足', self.analyze(data))

    def test_reject_tampered_reports_without_writing(self):
        data = self.check_report()
        for bad in [dict(data, schemaVersion=3), dict(data, privacyLines=-1),
                    dict(data, liveProcess=MARKER), dict(data, extra=MARKER),
                    dict(data, auditRows=0), dict(data, fileErrors=True),
                    json.dumps(data).replace('{', '{"schemaVersion":1,'), '{}', 'x' * 70000]:
            self.analyze(bad, invalid=True)

    def test_run_creates_separate_reports_and_preserves_prior_output(self):
        directory = self.root.parent
        for index in range(2):
            launcher = self.launcher if index else self.source_launcher
            subprocess.run([*launcher, '--run', str(self.root), str(directory)],
                           capture_output=True, check=True, timeout=20)
            folders = list(directory.glob('MRR-check-*'))
            self.assertEqual(len(folders), index+1)
            for folder in folders:
                raw = (folder / 'check.json').read_text()
                review = (folder / 'review.md').read_text(encoding='utf-8-sig')
                self.assertNotIn(MARKER, raw + review)
                self.assertEqual(json.loads(raw)['legacyEncrypted_4xx'], 1)
                self.assertIn('仅见拒绝', review)

    def test_one_click_contract_and_real_windows_when_available(self):
        launcher = WINDOWS / 'MRR-External-Check.cmd'
        script = launcher.read_text(encoding='utf-8')
        self.assertIn('DisableDelayedExpansion', script)
        self.assertIn('--run "%MRR_CHECK_ROOT%" "."', script)
        self.assertIn('--analyze "%~f1" "."', script)
        self.assertNotIn('--psql', script)
        self.assertNotIn('%*', script)
        if os.name != 'nt':
            return
        work = self.root.parent / 'portable package'
        work.mkdir()
        shutil.copy(launcher, work)
        shutil.copy(SOURCE, work)
        shutil.copytree(WINDOWS / 'templates', work / 'templates')
        env = dict(os.environ, MRR_CHECK_ROOT=str(self.root), JAVA_HOME=str(Path(JAVA).parent.parent))
        for index in range(2):
            args = [str(work / launcher.name)]
            if index:
                args.append(str(next(work.glob('MRR-check-*/check.json'))))
            subprocess.run(args, env=env, cwd=work, check=True, input=b'\n', timeout=30)
            self.assertEqual(len(list(work.glob('MRR-check-*/review.md'))), index+1)
        self.assertEqual(len(list(work.glob('MRR-check-*/check.json'))), 1)

    def test_unknown_flags_cannot_hide_an_incomplete_scan(self):
        data = self.check_report()
        data.update(partial=False, countsIncomplete=False, auditRows=0, legacyEncrypted_4xx=0,
                    legacyReview=False, firstUtcDay='UNKNOWN', lastUtcDay='UNKNOWN')
        review = self.analyze(data)
        self.assertIn('证据不足', review)
        self.assertNotIn('低风险', review)

    def test_logout_only_is_not_a_legacy_dependency(self):
        self.audit.write_text(event('/api/v1/external/archive/logout', method='POST'))
        review = self.analyze(self.check_report())
        self.assertIn('注销共 1 次', review)
        self.assertNotIn('观察到旧入口或候选流量', review)
