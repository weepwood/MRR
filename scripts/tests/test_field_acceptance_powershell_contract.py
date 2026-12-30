import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]


class FieldAcceptancePowerShellContractTest(unittest.TestCase):
    def test_windows_server_script_is_read_only_and_checks_server_2022(self):
        source = (ROOT / "scripts/windows-server2022-acceptance.ps1").read_text(encoding="utf-8")
        self.assertIn("Windows Server 2022", source)
        self.assertIn("BuildNumber -ge 20348", source)
        self.assertIn("Get-Service", source)
        self.assertNotIn("Start-Service", source)
        self.assertNotIn("Stop-Service", source)
        self.assertNotIn("Install-", source)
        self.assertNotIn("Remove-", source)

    def test_printer_script_requires_manual_evidence_and_preserves_queue(self):
        source = (ROOT / "scripts/windows-printer-acceptance.ps1").read_text(encoding="utf-8")
        self.assertIn("Get-Printer", source)
        self.assertIn("Get-PrintJob", source)
        self.assertIn("未提交测试页", source)
        self.assertIn("$after = @(Get-PrintJob", source)
        self.assertIn("Out-Printer", source)
        self.assertIn("ManualEvidenceId", source)
        self.assertIn("ManualVerifiedBy", source)
        self.assertIn("实际出纸", source)
        self.assertNotIn("Remove-PrintJob", source)
        self.assertNotIn("Cancel-PrintJob", source)


if __name__ == "__main__":
    unittest.main()
