import os
import ctypes
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
INSTALLER = ROOT / 'deploy/windows/install.ps1'


class WindowsAdminBootstrapTest(unittest.TestCase):
    @unittest.skipUnless(os.name == 'nt', 'requires Windows PowerShell 5.1')
    def test_generated_credential_has_private_ntfs_acl(self):
        if not ctypes.windll.shell32.IsUserAnAdmin():
            if os.getenv('CI'):
                self.fail('Windows CI must execute the credential ACL test elevated')
            self.skipTest('requires elevated Windows administrator')
        script = r'''param([string]$Installer, [string]$Directory)
$ErrorActionPreference = 'Stop'
$ast = [System.Management.Automation.Language.Parser]::ParseFile($Installer, [ref]$null, [ref]$null)
foreach ($name in @('Set-MrrPrivatePathAcl', 'New-RandomSecret', 'Initialize-MrrAdminBootstrap')) {
    $def = $ast.Find({ param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq $name }, $true)
    if ($null -eq $def) { throw "Missing function $name" }
    . ([scriptblock]::Create($def.Extent.Text))
}
$secrets = New-Item -ItemType Directory -Path (Join-Path $Directory 'secrets')
Set-MrrPrivatePathAcl -Path $secrets.FullName
$config = Join-Path $secrets.FullName 'application-secrets.properties'
Set-Content -LiteralPath $config -Value '# synthetic' -Encoding UTF8
Initialize-MrrAdminBootstrap -SecretsDir $secrets.FullName -SecretsFile $config -FreshInstall $true
$path = Join-Path $secrets.FullName 'initial-admin-password.txt'
$acl = Get-Acl -LiteralPath $path
$sid = [Security.Principal.SecurityIdentifier]
$sids = @($acl.GetAccessRules($true, $true, $sid) | ForEach-Object { $_.IdentityReference.Value } | Sort-Object)
if (-not $acl.AreAccessRulesProtected -or ($sids -join ',') -ne 'S-1-5-18,S-1-5-32-544') { throw 'Credential ACL is not restricted' }
'''
        with tempfile.TemporaryDirectory(prefix='mrr-admin-acl-') as directory:
            path = Path(directory) / 'check.ps1'
            path.write_text(script, encoding='utf-8-sig')
            result = subprocess.run(
                ['powershell.exe', '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass',
                 '-File', str(path), str(INSTALLER), directory],
                capture_output=True, text=True, errors='replace', timeout=30,
                env={key: value for key, value in os.environ.items() if key.casefold() != 'psmodulepath'},
            )
            self.assertEqual(result.returncode, 0, result.stderr)

    @unittest.skipUnless(os.name == 'nt', 'requires Windows PowerShell 5.1')
    def test_first_install_generates_once_and_preserves_on_retry(self):
        script = r'''param([string]$Installer, [string]$Directory)
$ErrorActionPreference = 'Stop'
$ast = [System.Management.Automation.Language.Parser]::ParseFile($Installer, [ref]$null, [ref]$null)
foreach ($name in @('New-RandomSecret', 'Get-MrrFreshInstallState', 'Initialize-MrrAdminBootstrap')) {
    $def = $ast.Find({ param($node) $node -is [System.Management.Automation.Language.FunctionDefinitionAst] -and $node.Name -eq $name }, $true)
    if ($null -eq $def) { throw "Missing function $name" }
    . ([scriptblock]::Create($def.Extent.Text))
}
$script:aclCalls = 0
$script:populatedBeforeAcl = $false
function Set-MrrPrivatePathAcl {
    param([string]$Path)
    $script:aclCalls++
    if ((Get-Item -LiteralPath $Path).Length -gt 0) { $script:populatedBeforeAcl = $true }
}
$config = Join-Path $Directory 'application-secrets.properties'
if (-not (Get-MrrFreshInstallState -SecretsDir $Directory -SecretsFile $config)) { throw 'Fresh installation not detected' }
Set-Content -LiteralPath $config -Value '# synthetic' -Encoding UTF8
if (-not (Get-MrrFreshInstallState -SecretsDir $Directory -SecretsFile $config)) { throw 'Interrupted fresh installation not recovered' }
Initialize-MrrAdminBootstrap -SecretsDir $Directory -SecretsFile $config -FreshInstall $true
$secretPath = Join-Path $Directory 'initial-admin-password.txt'
$first = (Get-Content -LiteralPath $secretPath -Raw -Encoding UTF8).Trim()
if ($first -notmatch '^[A-Za-z0-9_-]{32}$') { throw 'Invalid generated credential' }
if ($script:aclCalls -lt 1) { throw 'Credential ACL was not applied' }
if ($script:populatedBeforeAcl) { throw 'Credential was populated before ACL restriction' }
$before = Get-Content -LiteralPath $config -Raw -Encoding UTF8
if ($before -notmatch 'mrr\.bootstrap\.admin-secret-file=') { throw 'Missing bootstrap path' }
Initialize-MrrAdminBootstrap -SecretsDir $Directory -SecretsFile $config -FreshInstall $false
if ((Get-Content -LiteralPath $secretPath -Raw -Encoding UTF8).Trim() -ne $first) { throw 'Credential changed on retry' }
if ((Get-Content -LiteralPath $config -Raw -Encoding UTF8) -ne $before) { throw 'Configuration changed on retry' }
$existing = Join-Path $Directory 'existing'
New-Item -ItemType Directory -Path $existing | Out-Null
$existingConfig = Join-Path $existing 'application-secrets.properties'
Set-Content -LiteralPath $existingConfig -Value '# existing' -Encoding UTF8
if (Get-MrrFreshInstallState -SecretsDir $existing -SecretsFile $existingConfig) { throw 'Existing installation treated as fresh' }
Initialize-MrrAdminBootstrap -SecretsDir $existing -SecretsFile $existingConfig -FreshInstall $false
if (Test-Path -LiteralPath (Join-Path $existing 'initial-admin-password.txt')) { throw 'Unexpected credential for existing install' }
$orphan = Join-Path $existing 'initial-admin-password.txt'
Set-Content -LiteralPath $orphan -Value 'partial' -Encoding UTF8
$failed = $false
try { Initialize-MrrAdminBootstrap -SecretsDir $existing -SecretsFile $existingConfig -FreshInstall $false }
catch { $failed = $true }
if (-not $failed) { throw 'Incomplete credential was accepted' }
if ((Get-Content -LiteralPath $existingConfig -Raw -Encoding UTF8) -match 'mrr\.bootstrap\.admin-secret-file=') { throw 'Incomplete credential was configured' }
'''
        with tempfile.TemporaryDirectory(prefix='mrr-admin-bootstrap-') as directory:
            path = Path(directory) / 'check.ps1'
            path.write_text(script, encoding='utf-8-sig')
            result = subprocess.run(
                ['powershell.exe', '-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass',
                 '-File', str(path), str(INSTALLER), directory],
                capture_output=True, text=True, errors='replace', timeout=30,
                env={key: value for key, value in os.environ.items() if key.casefold() != 'psmodulepath'},
            )
            self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == '__main__':
    unittest.main()
