import re
import shutil
import subprocess
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
DOC = ROOT / "docs/engineering/admin-password-recovery.md"
CONTROLLER = ROOT / "backend-repo/src/main/java/com/weepwood/imgapi/controller/UserController.java"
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
        blocks = re.findall(r"```sql\s*\n(.*?)\n```", self.doc, re.DOTALL)
        updates = [sql for sql in blocks if re.search(r"(?i)UPDATE\s+app\.mr_auth_user", sql)]
        self.assertEqual(1, len(updates))
        update = updates[0]
        self.assertRegex(update, r"(?i)upper\(role_code\)\s*=\s*'ADMIN'")
        self.assertRegex(update, r"(?i)password_version\s*=\s*password_version\s*\+\s*1")
        self.assertRegex(update, r"(?i)status\s*=\s*'active'")
        self.assertRegex(blocks[0], r"(?im)^BEGIN;\s*$")
        self.assertIn("public.crypt(", update)
        self.assertIn("public.gen_salt(", update)
        self.assertIn("COMMIT;", self.doc)
        self.assertIn("ROLLBACK;", self.doc)
        self.assertIn("手工 SQL 不产生应用审计", self.doc)
        self.assertIn("无法确保不会记录明文", self.doc)

    def test_manual_sql_locks_and_records_version_before_reset(self):
        blocks = re.findall(r"```sql\s*\n(.*?)\n```", self.doc, re.DOTALL)
        locked = [index for index, sql in enumerate(blocks) if re.search(r"(?i)FOR\s+UPDATE\s*;", sql)]
        updates = [index for index, sql in enumerate(blocks) if re.search(r"(?i)UPDATE\s+app\.mr_auth_user", sql)]
        self.assertEqual(1, len(locked), "The current account version must be locked before the reset")
        self.assertEqual(1, len(updates), "The reset must contain exactly one account update")
        self.assertLess(locked[0], updates[0], "The operator must check the version before executing the update")
        query = blocks[locked[0]]
        self.assertRegex(query, r"(?i)SELECT[\s\S]*password_version[\s\S]*FROM\s+app\.mr_auth_user")
        self.assertRegex(query, r"(?i)status\s*=\s*'active'")
        self.assertRegex(query, r"(?i)upper\(role_code\)\s*=\s*'ADMIN'")
        self.assertIn("记录操作前的 `password_version`", self.doc)


if __name__ == "__main__":
    unittest.main()
