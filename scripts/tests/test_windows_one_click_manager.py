import os
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[2]
WINDOWS_DEPLOY = ROOT / 'deploy/windows'
UTF8_BOM = b'\xef\xbb\xbf'


class WindowsOneClickManagerTest(unittest.TestCase):
    @unittest.skipUnless(os.name == 'nt', 'ACL integration test requires Windows PowerShell 5.1')
    def test_installer_removes_existing_explicit_access_to_private_paths(self):
        script = r'''param([string]$Installer, [string]$Directory)
$ErrorActionPreference = 'Stop'
$ast = [System.Management.Automation.Language.Parser]::ParseFile($Installer, [ref]$null, [ref]$null)
$definition = $ast.Find({ param($node)
    $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq 'Set-MrrPrivatePathAcl'
}, $true)
if ($null -eq $definition) { throw 'Missing installer ACL function' }
. ([scriptblock]::Create($definition.Extent.Text))
$private = New-Item -ItemType Directory -Path (Join-Path $Directory 'private')
$file = New-Item -ItemType File -Path (Join-Path $private.FullName 'synthetic.txt')
$everyone = [Security.Principal.SecurityIdentifier]::new('S-1-1-0')
$identityType = [Security.Principal.SecurityIdentifier]
foreach ($target in @($private, $file)) {
    $acl = Get-Acl -LiteralPath $target.FullName
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($everyone, 'Read', 'Allow'))
    Set-Acl -LiteralPath $target.FullName -AclObject $acl
    Set-MrrPrivatePathAcl -Path $target.FullName
    $acl = Get-Acl -LiteralPath $target.FullName
    $sids = @($acl.GetAccessRules($true, $true, $identityType) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object)
    if (-not $acl.AreAccessRulesProtected -or ($sids -join ',') -ne 'S-1-5-18,S-1-5-32-544') {
        throw 'Unexpected private ACL or an explicit rule survived'
    }
}
'''
        with tempfile.TemporaryDirectory(prefix='mrr-acl-') as directory:
            path = Path(directory) / 'check-acl.ps1'
            path.write_text(script, encoding='utf-8-sig')
            result = subprocess.run(
                ['powershell.exe', '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File',
                 str(path), str(WINDOWS_DEPLOY / 'install.ps1'), directory],
                capture_output=True, text=True, errors='replace', timeout=30,
                # GitHub starts Python from pwsh; let Windows PowerShell discover its own inbox modules.
                env={key: value for key, value in os.environ.items() if key.casefold() != 'psmodulepath'},
            )
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_manager_reuses_existing_control_scripts(self):
        manager = (WINDOWS_DEPLOY / 'mrr-manager.ps1').read_text(encoding='utf-8-sig')

        self.assertIn('System.Windows.Forms', manager)
        self.assertIn("Join-Path $Root 'ops\\mrrctl.ps1'", manager)
        self.assertIn("Join-Path $Root 'ops\\nginxctl.ps1'", manager)
        self.assertIn("@('start', 'all')", manager)
        self.assertIn("@('stop', 'all')", manager)
        self.assertIn("@('restart', 'all')", manager)
        self.assertIn("@('maintenance', 'on'", manager)
        self.assertIn("@('maintenance', 'off')", manager)
        self.assertIn("@('frontend', 'embedded')", manager)
        self.assertIn("@('frontend', 'external')", manager)
        self.assertIn("@('deploy', $dialog.FileName)", manager)
        self.assertIn("@('doctor')", manager)
        self.assertIn("@('versions')", manager)
        self.assertIn("@('test')", manager)
        self.assertIn("@('reload')", manager)
        self.assertIn('前端模式：', manager)

    def test_background_invocation_splats_each_argument(self):
        manager = (WINDOWS_DEPLOY / 'mrr-manager.ps1').read_text(encoding='utf-8-sig')

        self.assertIn('`$invokeArguments = @($literalArguments)', manager)
        self.assertIn('& $scriptLiteral @invokeArguments', manager)
        self.assertNotIn('& $scriptLiteral @($literalArguments)', manager)

    def test_manager_has_uac_double_click_entry_and_self_test(self):
        manager = (WINDOWS_DEPLOY / 'mrr-manager.ps1').read_text(encoding='utf-8-sig')
        wrapper = (WINDOWS_DEPLOY / 'MRR-Manager.cmd').read_text(encoding='utf-8')

        self.assertIn('-Verb RunAs', manager)
        self.assertIn('-STA', manager)
        self.assertIn('[switch]$SelfTest', manager)
        self.assertIn("'MRR 一键管理中心'", manager)
        self.assertIn('mrr-manager.ps1', wrapper)
        self.assertIn('-STA', wrapper)
        self.assertIn('%*', wrapper)
        self.assertIn('if /I "%~1"=="-SelfTest"', wrapper)

    def test_windows_powershell_scripts_use_utf8_bom(self):
        scripts = sorted(WINDOWS_DEPLOY.rglob('*.ps1'))
        self.assertGreaterEqual(len(scripts), 5)

        for script in scripts:
            raw = script.read_bytes()
            self.assertTrue(
                raw.startswith(UTF8_BOM),
                f'{script.relative_to(ROOT)} must use UTF-8 with BOM for Windows PowerShell 5.1',
            )
            raw.decode('utf-8-sig')

    def test_cmd_launchers_use_utf8_without_bom_and_switch_code_page(self):
        launchers = sorted(WINDOWS_DEPLOY.glob('*.cmd'))
        self.assertGreaterEqual(len(launchers), 2)

        for launcher in launchers:
            raw = launcher.read_bytes()
            self.assertFalse(
                raw.startswith(UTF8_BOM),
                f'{launcher.relative_to(ROOT)} must not start with a BOM because cmd.exe would treat it as command text',
            )
            text = raw.decode('utf-8')
            lines = [line.strip() for line in text.splitlines() if line.strip()]
            self.assertEqual(lines[0].lower(), '@echo off')
            chcp_index = next((index for index, line in enumerate(lines) if line.lower().startswith('chcp 65001')), None)
            self.assertIsNotNone(chcp_index, f'{launcher.relative_to(ROOT)} must switch to UTF-8 code page')
            first_non_ascii = next(
                (index for index, line in enumerate(lines) if any(ord(char) > 127 for char in line)),
                None,
            )
            if first_non_ascii is not None:
                self.assertLess(chcp_index, first_non_ascii)

    @unittest.skipUnless(os.name == 'nt', 'CMD launcher integration test requires Windows')
    def test_cmd_launcher_runs_manager_self_test_on_windows(self):
        wrapper = WINDOWS_DEPLOY / 'MRR-Manager.cmd'
        completed = subprocess.run(
            [
                os.environ.get('ComSpec', 'cmd.exe'),
                '/d',
                '/c',
                str(wrapper),
                '-SelfTest',
                '-Root',
                str(ROOT),
            ],
            cwd=ROOT,
            capture_output=True,
            text=True,
            encoding='utf-8',
            errors='replace',
            check=False,
        )
        self.assertEqual(
            completed.returncode,
            0,
            'CMD launcher self-test failed:\n'
            f'stdout:\n{completed.stdout}\n'
            f'stderr:\n{completed.stderr}',
        )

    def test_installer_copies_manager_and_enables_embedded_frontend(self):
        installer = (WINDOWS_DEPLOY / 'install.ps1').read_text(encoding='utf-8-sig')

        self.assertIn("Join-Path $scriptDir 'mrr-manager.ps1'", installer)
        self.assertIn("Join-Path $Root 'ops\\mrr-manager.ps1'", installer)
        self.assertIn("Join-Path $scriptDir 'MRR-Manager.cmd'", installer)
        self.assertIn("Join-Path $Root 'ops\\MRR-Manager.cmd'", installer)
        self.assertIn("Join-Path $Root 'ops\\MRR-管理中心.cmd'", installer)
        self.assertIn("templates\\frontend-mode-embedded.inc", installer)
        self.assertIn("config\\nginx\\frontend-mode.inc", installer)

    def test_frontend_mode_controller_validates_bundled_jar_and_keeps_external_fallback(self):
        controller = (WINDOWS_DEPLOY / 'mrrctl.ps1').read_text(encoding='utf-8-sig')
        nginx = (WINDOWS_DEPLOY / 'templates/nginx.conf').read_text(encoding='utf-8')
        embedded = (WINDOWS_DEPLOY / 'templates/frontend-mode-embedded.inc').read_text(encoding='utf-8')
        external = (WINDOWS_DEPLOY / 'templates/frontend-mode-external.inc').read_text(encoding='utf-8')

        self.assertIn("'frontend'", controller)
        self.assertIn('Assert-BundledFrontendJar', controller)
        self.assertIn('Test-BundledFrontendJar', controller)
        self.assertIn('BOOT-INF/classes/static/index.html', controller)
        self.assertIn('Set-FrontendMode $Target', controller)
        self.assertIn('Assert-Release $source $true', controller)
        self.assertIn('Assert-Release $release', controller)
        self.assertIn('请先执行 frontend external，再进行回滚', controller)
        self.assertIn('frontend-mode.inc', nginx)
        self.assertIn('proxy_pass http://mrr_backend', embedded)
        self.assertIn('current/frontend', external)
        self.assertIn('try_files $uri $uri/ /index.html', external)

    def test_existing_server_migration_validates_current_jar_before_switch(self):
        migration = (WINDOWS_DEPLOY / 'migrate-embedded-frontend.ps1').read_text(encoding='utf-8-sig')

        self.assertIn('Assert-BundledFrontendJar', migration)
        self.assertIn("current\\backend\\mrr-backend.jar", migration)
        self.assertLess(
            migration.index('Assert-BundledFrontendJar $currentJar'),
            migration.index('Set-Content -LiteralPath $nginxConfig'),
        )

    def test_release_workflow_embeds_frontend_and_keeps_external_fallback(self):
        workflow = (ROOT / '.github/workflows/windows-release-package.yml').read_text(encoding='utf-8')

        self.assertIn('embed_frontend_in_jar.py embed', workflow)
        self.assertIn('embed_frontend_in_jar.py verify', workflow)
        self.assertIn('cp -a frontend-fantastic-admin/dist/. "${PACKAGE_DIR}/frontend/"', workflow)
        self.assertIn('cp -a deploy/windows/. "${PACKAGE_DIR}/deploy/windows/"', workflow)
        self.assertIn('find backend frontend docs deploy runtime', workflow)

    @unittest.skipUnless(shutil.which('powershell.exe') or shutil.which('pwsh'), 'PowerShell required')
    def test_identity_accepts_boot_full_mode_but_never_a_conflicting_commit(self):
        # Load only the two pure functions. No entry point, service or network is invoked.
        script = r"""
$ErrorActionPreference = 'Stop'
$errors = $null
$tree = [System.Management.Automation.Language.Parser]::ParseFile(
    (Resolve-Path 'deploy/windows/mrrctl.ps1').Path, [ref]$null, [ref]$errors)
if ($errors.Count) { throw $errors[0] }
foreach ($name in @('Test-ObjectProperty', 'Assert-RunningIdentity')) {
    $node = $tree.Find({param($x) $x -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $x.Name -eq $name}, $true)
    . ([scriptblock]::Create($node.Extent.Text))
}
function Get-RunningInfo { return $script:reply }
$sha = 'b' * 40
$manifest = [pscustomobject]@{productVersion='1.2.20'; gitCommit=$sha}
foreach ($case in @(
    @{id='bbbbbbb'; ok=$true},
    @{id=[pscustomobject]@{full=$sha; abbrev='bbbbbbb'}; ok=$true},
    @{id=[pscustomobject]@{full=$sha; abbrev='aaaaaaa'}; ok=$false},
    @{id=[pscustomobject]@{abbrev='bbbbbbb'}; ok=$false},
    @{id=''; ok=$false},
    @{id='bbbb'; ok=$false},
    @{id=('a' * 40); ok=$false}
)) {
    $script:reply = [pscustomobject]@{build=[pscustomobject]@{version='1.2.20'}; git=[pscustomobject]@{commit=[pscustomobject]@{id=$case.id}}}
    $accepted = $true
    try { Assert-RunningIdentity $manifest } catch { $accepted = $false }
    if ($accepted -ne $case.ok) { throw 'unexpected identity verdict' }
}
"""
        subprocess.run([shutil.which('powershell.exe') or shutil.which('pwsh'),
                        '-NoProfile', '-NonInteractive', '-Command', script], cwd=ROOT, check=True, timeout=30)

    def test_start_all_restores_access(self):
        controller = (WINDOWS_DEPLOY / 'mrrctl.ps1').read_text(encoding='utf-8-sig')

        self.assertIn("if ($Name -eq 'all') { Set-Maintenance $false }", controller)


if __name__ == '__main__':
    unittest.main()
