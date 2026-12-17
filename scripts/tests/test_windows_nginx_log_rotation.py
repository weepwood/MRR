import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
DEPLOY = ROOT / 'deploy/windows'


class WindowsNginxLogRotationTest(unittest.TestCase):
    @property
    def script(self) -> str:
        return (DEPLOY / 'rotate-nginx-logs.ps1').read_text(encoding='utf-8-sig')

    def test_script_rotates_all_entry_logs_with_retention_and_size_caps(self):
        script = self.script

        for name in ('access.log', 'access-audit.jsonl', 'error.log'):
            self.assertIn(name, script)
        self.assertIn('Set-StrictMode -Version Latest', script)
        self.assertIn("$ErrorActionPreference = 'Stop'", script)
        self.assertIn('RetentionDays', script)
        self.assertIn('MaxArchiveBytes', script)
        self.assertIn('GZipStream', script)
        self.assertIn("logs\\nginx", script)
        self.assertIn('archive', script)

    def test_script_stops_gateway_only_around_moving_and_always_restarts(self):
        script = self.script

        self.assertIn("$GatewayService = 'MRR-Gateway'", script)
        self.assertLess(script.index('Stop-Service -Name $GatewayService'),
                        script.index('Move-Item -LiteralPath $path'))
        self.assertLess(script.index('Move-Item -LiteralPath $path'),
                        script.index('Start-Service -Name $GatewayService'))
        self.assertIn('finally {', script)
        # 压缩必须在网关恢复之后进行，缩短停止窗口。
        self.assertLess(script.index('Start-Service -Name $GatewayService'),
                        script.index('Compress-RotatedFile -Path $file'))

    def test_script_never_deletes_active_log_files_directly(self):
        script = self.script

        self.assertNotIn("Remove-Item -LiteralPath (Join-Path $LogDir", script)
        self.assertIn('Wait-GatewayState', script)
        self.assertIn('超时，放弃本次日志轮转', script)

    def test_installer_copies_script_and_registers_fixed_daily_task(self):
        installer = (DEPLOY / 'install.ps1').read_text(encoding='utf-8-sig')

        self.assertIn("Join-Path $scriptDir 'rotate-nginx-logs.ps1'", installer)
        self.assertIn("Join-Path $Root 'ops\\rotate-nginx-logs.ps1'", installer)
        self.assertIn("$logTaskName = 'MRR-Nginx-Log-Rotation'", installer)
        self.assertIn("New-ScheduledTaskTrigger -Daily -At '03:20'", installer)
        self.assertIn("-User 'SYSTEM' -RunLevel Highest", installer)
        # 任务动作只允许固定脚本与 Root 参数，不接受用户提供的命令。
        self.assertIn(
            """$logTaskArgs = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $rotateScript + '" -Root "' + $Root + '"'""",
            installer,
        )
        self.assertNotIn('Read-Host', installer.split('$logTaskName', 1)[1])

    def test_readme_documents_rotation_and_existing_server_steps(self):
        readme = (DEPLOY / 'README.md').read_text(encoding='utf-8-sig')

        self.assertIn('MRR-Nginx-Log-Rotation', readme)
        self.assertIn('rotate-nginx-logs.ps1', readme)
        self.assertIn('logs\\nginx\\archive', readme)


if __name__ == '__main__':
    unittest.main()
