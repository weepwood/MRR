import contextlib
import importlib.util
import io
import json
import os
import sys
import threading
import unittest
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "scripts/his_integration_probe.py"
spec = importlib.util.spec_from_file_location("mrr_his_integration_probe", SCRIPT)
probe = importlib.util.module_from_spec(spec)
sys.modules[spec.name] = probe
spec.loader.exec_module(probe)


class HisProbeTest(unittest.TestCase):
    def test_signature_is_deterministic_and_digest_is_redacted(self):
        body = b'{"externalUserId":"synthetic-user","archives":[{"bah":"SYN-001"}]}'
        signature = probe.canonical_signature("synthetic-secret", "1700000000", "nonce", body)
        self.assertEqual(len(signature), 64)
        self.assertEqual(
            signature,
            "249b2602bbc6ca1baceaa9bb3f64e82667f6864d313119699dd0646b9ab9c94b",
        )
        self.assertEqual(probe.redacted_host("https://his.example.test:8443/base"), "his.example.test:8443")
        self.assertNotIn("synthetic-secret", probe.redacted_digest("synthetic-secret"))

    def test_config_rejects_credentials_and_non_positive_timeout(self):
        environment = {
            "MRR_HIS_BASE_URL": "https://user:password@his.example.test",
            "MRR_HIS_CLIENT_ID": "client",
            "MRR_HIS_HMAC_SECRET": "secret",
            "MRR_HIS_EXTERNAL_USER_ID": "user",
            "MRR_HIS_BAH": "SYN-001",
        }
        with patch.dict(os.environ, environment, clear=False):
            with self.assertRaises(probe.ProbeConfigurationError):
                probe.load_config(30)
            with patch.dict(os.environ, {"MRR_HIS_BASE_URL": "https://his.example.test"}, clear=False):
                with self.assertRaises(probe.ProbeConfigurationError):
                    probe.load_config(0)

    def run_fake_probe(self, image_list=None, allow_download=True, context_status=200):
        image_list = [{"id": 7}] if image_list is None else image_list
        state = {"tickets": 0, "sessions": 0, "logout": 0}
        sensitive = {
            "ticket": "synthetic-ticket",
            "session": "synthetic-session",
            "external": "synthetic-external-user",
            "bah": "SYN-001",
            "secret": "synthetic-secret",
        }

        class Handler(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def reply(self, status, body, headers=None):
                payload = body if isinstance(body, bytes) else json.dumps(body).encode("utf-8")
                self.send_response(status)
                for key, value in (headers or {}).items():
                    self.send_header(key, value)
                self.send_header("Content-Length", str(len(payload)))
                self.end_headers()
                self.wfile.write(payload)

            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                self.rfile.read(length)
                path = self.path.split("?", 1)[0]
                if path == probe.TICKET_PATH:
                    state["tickets"] += 1
                    if self.headers.get("X-MRR-Signature") == "0" * 64:
                        self.reply(401, {"code": 401, "message": "invalid signature"})
                    else:
                        self.reply(200, {"code": 200, "data": {"ticket": sensitive["ticket"]}}, {"X-Request-Id": "req-ticket"})
                elif path == probe.SESSION_PATH:
                    state["sessions"] += 1
                    if state["sessions"] == 1:
                        self.reply(
                            200,
                            {"code": 200, "data": {"clientId": "synthetic-client"}},
                            {"Set-Cookie": f"MRR_ARCHIVE_SESSION={sensitive['session']}; Path=/api/v1/external/archive; HttpOnly"},
                        )
                    else:
                        self.reply(401, {"code": 401, "message": "ticket already consumed"})
                elif path == probe.LOGOUT_PATH:
                    state["logout"] += 1
                    self.reply(
                        200,
                        {"code": 200, "data": None},
                        {"Set-Cookie": "MRR_ARCHIVE_SESSION=; Path=/api/v1/external/archive; Max-Age=0"},
                    )
                else:
                    self.reply(404, {"code": 404})

            def do_GET(self):
                path = self.path.split("?", 1)[0]
                cookie = self.headers.get("Cookie", "")
                if path == probe.CONTEXT_PATH:
                    if sensitive["session"] not in cookie:
                        self.reply(401, {"code": 401})
                    elif context_status != 200:
                        self.reply(context_status, {"code": context_status})
                    else:
                        self.reply(200, {"code": 200, "data": {"cases": [{"bah": sensitive["bah"]}]}})
                elif path == probe.IMAGES_PATH:
                    self.reply(200, {"code": 200, "data": image_list})
                elif path == f"{probe.IMAGE_PATH}/7":
                    self.reply(200, b"synthetic-image-bytes", {"Content-Type": "image/jpeg", "X-Request-Id": "req-image"})
                elif path == probe.DOWNLOAD_PATH:
                    self.reply(200, b"synthetic-zip-bytes", {"Content-Type": "application/zip"})
                else:
                    self.reply(401, {"code": 401})

        with HTTPServer(("127.0.0.1", 0), Handler) as server:
            worker = threading.Thread(target=server.serve_forever, args=(0.01,), daemon=True)
            worker.start()
            config = probe.ProbeConfig(
                base_url=f"http://127.0.0.1:{server.server_port}",
                client_id="synthetic-client",
                secret=sensitive["secret"],
                external_user_id=sensitive["external"],
                bah=sensitive["bah"],
                sjh="",
                allow_download=allow_download,
                timeout=5,
            )
            try:
                report = probe.run_probe(config)
            finally:
                server.shutdown()
                worker.join()
        return report, state, sensitive

    def test_full_probe_passes_and_report_contains_no_sensitive_values(self):
        report, state, sensitive = self.run_fake_probe()
        serialized = json.dumps(report, ensure_ascii=False)
        self.assertEqual(report["overall"], "PASS")
        self.assertEqual(state["sessions"], 2)
        self.assertEqual(state["logout"], 1)
        for value in sensitive.values():
            self.assertNotIn(value, serialized)
        self.assertTrue(all("requestId" in item for item in report["steps"]))

    def test_missing_image_is_blocked_and_stays_blocked(self):
        report, _, _ = self.run_fake_probe(image_list=[] , allow_download=False)
        self.assertEqual(report["overall"], "BLOCKED")
        self.assertTrue(any(item["name"] == "read-image-list" for item in report["steps"]))

    def test_context_http_failure_is_fail_not_blocked(self):
        report, _, _ = self.run_fake_probe(allow_download=False, context_status=503)
        self.assertEqual(report["overall"], "FAIL")

    def test_main_reports_missing_environment_without_secret_arguments(self):
        output = io.StringIO()
        with patch.dict(os.environ, {}, clear=True), contextlib.redirect_stdout(output), contextlib.redirect_stderr(output):
            with patch.object(sys, "argv", ["his_integration_probe", "--timeout", "1"]):
                result = probe.main()
        self.assertEqual(result, 2)
        self.assertIn("BLOCKED", output.getvalue())


if __name__ == "__main__":
    unittest.main()
