import contextlib
import importlib.util
import io
import json
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest.mock import patch

SCRIPT = Path(__file__).resolve().parents[2] / 'backend-repo/scripts/simulate-external-archive.py'
spec = importlib.util.spec_from_file_location('external_simulator', SCRIPT)
sim = importlib.util.module_from_spec(spec)
spec.loader.exec_module(sim)


class SimulatorTest(unittest.TestCase):
    def simulate(self, logout_results, context_code=200):
        calls = []

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def do_POST(self):
                self.rfile.read(int(self.headers.get('Content-Length', 0)))
                path = self.path.split('?')[0]
                calls.append((self.command, path, self.headers.get('Cookie')))
                status, code, data = 200, 200, {}
                if path == sim.TICKET_PATH:
                    data = {'ticket': 'synthetic-ticket'}
                elif path == sim.SESSION_PATH:
                    data = {'clientId': 'synthetic-client'}
                elif path == sim.CONTEXT_PATH:
                    code = context_code
                    data = {'cases': [{'bah': 'synthetic-record'}]}
                elif path == sim.IMAGES_PATH:
                    data = [{'id': 1}]
                elif path == sim.LOGOUT_PATH:
                    status, code = logout_results.pop(0) if logout_results else (400, 400)
                self.send_response(status)
                if path == sim.SESSION_PATH:
                    self.send_header('Set-Cookie', 'MRR_ARCHIVE_SESSION=synthetic-session; Path=/api/v1/external/archive; HttpOnly')
                image = path == sim.IMAGE_PATH + '/1'
                self.send_header('Content-Type', 'image/jpeg' if image else 'application/json')
                self.end_headers()
                payload = {'data': data, 'message': 'synthetic-error'}
                if code is not None:
                    payload['code'] = code
                self.wfile.write(b'img' if image else b'<html>' if status == 502 else json.dumps(payload).encode())

            do_GET = do_POST

        with HTTPServer(('127.0.0.1', 0), Handler) as server:
            worker = threading.Thread(target=server.serve_forever, args=(0.01,))
            worker.start()
            argv = ['simulate', '--base-url', f'http://127.0.0.1:{server.server_port}',
                    '--client-id', 'test', '--secret', 'sample', '--external-user-id', 'test', '--bah', 'sample']
            output = io.StringIO()
            try:
                with patch.object(sys, 'argv', argv), patch.dict('os.environ', {'no_proxy': '*'}), \
                        contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
                    result = sim.main()
            finally:
                server.shutdown()
                worker.join()
        self.assertNotIn('synthetic-', output.getvalue())
        self.assertEqual(sum(path == sim.SESSION_PATH for _, path, _ in calls), 1)
        return result, [call for call in calls if call[1] == sim.LOGOUT_PATH]

    def test_stream_and_retry_once_with_same_cookie(self):
        for failure in [(502, None), (503, 503), (200, 503)]:
            with self.subTest(failure=failure):
                result, calls = self.simulate([failure, (200, 200)])
                self.assertEqual(result, 0)
                self.assertEqual(calls, [('POST', sim.LOGOUT_PATH, 'MRR_ARCHIVE_SESSION=synthetic-session')] * 2)

    def test_context_failure_still_logs_out(self):
        result, calls = self.simulate([(200, 200)], context_code=403)
        self.assertEqual(result, 1)
        self.assertEqual(len(calls), 1)

    def test_unconfirmed_logout_fails_and_retries_are_bounded(self):
        for failure, count in [((200, None), 1), ((403, 403), 1), ((503, 503), 2)]:
            with self.subTest(failure=failure):
                result, calls = self.simulate([failure] * 3)
                self.assertEqual(result, 1)
                self.assertEqual(len(calls), count)
