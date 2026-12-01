import re
import shutil
import subprocess
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
DOC = ROOT / "docs/engineering/admin-password-recovery.md"
CONTROLLER = ROOT / "backend-repo/src/main/java/com/zjcxph/imgapi/controller/UserController.java"
POWERSHELL = shutil.which("powershell.exe") or shutil.which("pwsh")


class AdminPasswordRecoveryDocTest(unittest.TestCase):
    def setUp(self):
        self.doc = DOC.read_text(encoding="utf-8")

    def test_reset_endpoint_matches_controller_mapping(self):
        controller = CONTROLLER.read_text(encoding="utf-8")
        self.assertIn('@RequestMapping("/api/v1/auth")', controller)
        self.assertIn('@PostMapping("/users/{id}/password/reset")', controller)
        self.assertIn("POST /api/v1/auth/users/{id}/password/reset", self.doc)
        self.assertNotIn("POST /api/v1/users/{id}/password/reset", self.doc)

    def test_generator_uses_cryptographic_randomness(self):
        code = re.search(r"```powershell\s*\n(.*?)\n```", self.doc, re.DOTALL).group(1)
        self.assertIn("[System.Security.Cryptography.RandomNumberGenerator]::Create()", code)
        self.assertNotIn("Get-Random", code)

    @unittest.skipUnless(POWERSHELL, "PowerShell is required to execute the documented generator")
    def test_generator_runs_and_returns_distinct_32_character_values(self):
        code = re.search(r"```powershell\s*\n(.*?)\n```", self.doc, re.DOTALL).group(1)
        values = []
        for _ in range(3):
            result = subprocess.run([POWERSHELL, "-NoProfile", "-NonInteractive", "-Command", code],
                                    capture_output=True, text=True, timeout=20)
            self.assertEqual(0, result.returncode, "The documented generator did not run successfully")
            value = result.stdout.strip()
            self.assertTrue(bool(re.fullmatch(r"[A-Za-z0-9_-]{32}", value)),
                            "The generator returned an invalid value")
            values.append(value)
        self.assertEqual(3, len(set(values)), "Independent generator runs returned identical values")

    def test_manual_sql_targets_active_administrators_and_documents_audit(self):
        sql = re.search(r"```sql\s*\n(.*?)\n```", self.doc, re.DOTALL).group(1)
        self.assertRegex(sql, r"(?i)upper\(role_code\)\s*=\s*'ADMIN'")
        self.assertRegex(sql, r"(?i)password_version\s*=\s*password_version\s*\+\s*1")
        self.assertRegex(sql, r"(?i)status\s*=\s*'active'")
        self.assertRegex(sql, r"(?im)^BEGIN;\s*$")
        self.assertIn("public.crypt(", sql)
        self.assertIn("public.gen_salt(", sql)
        self.assertIn("COMMIT;", self.doc)
        self.assertIn("ROLLBACK;", self.doc)
        self.assertIn("手工 SQL 不产生应用审计", self.doc)
        self.assertIn("无法确保不会记录明文", self.doc)


if __name__ == "__main__":
    unittest.main()
