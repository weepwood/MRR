# Explicit opt-in, executed by an administrator on the deployment host.
[CmdletBinding(SupportsShouldProcess)]
param([string]$Root = 'C:\MRR')
$ErrorActionPreference = 'Stop'
$identity = [Security.Principal.WindowsIdentity]::GetCurrent()
$principal = [Security.Principal.WindowsPrincipal]::new($identity)
if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
    throw '请使用管理员 PowerShell 安装重启任务。'
}
$Root = (Resolve-Path -LiteralPath $Root).Path
$ctl = Join-Path $Root 'ops\mrrctl.ps1'
if (-not (Test-Path -LiteralPath $ctl -PathType Leaf)) { throw '找不到已安装的 mrrctl.ps1。' }
if (-not (Get-Service -Name 'MRR-Backend' -ErrorAction SilentlyContinue)) { throw 'MRR-Backend 未安装。' }
# No user-supplied command or web-facing task parameters. Protect ops and config ACLs.
$taskName = 'MRR-Backend-Restart'
$existing = Get-ScheduledTask -TaskName $taskName -TaskPath '\' -ErrorAction SilentlyContinue
if ($existing) { throw '任务已存在；请先由运维人员检查现有定义，不自动覆盖。' }
$powerShell = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
$arguments = '-NoProfile -NonInteractive -File "' + $ctl + '" restart backend -Root "' + $Root + '"'
$action = New-ScheduledTaskAction -Execute $powerShell -Argument $arguments
$settings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 10)
if ($PSCmdlet.ShouldProcess($taskName, '注册仅供按需运行的后端重启任务')) {
    Register-ScheduledTask -TaskName $taskName -TaskPath '\' -Action $action -Settings $settings -User 'SYSTEM' -RunLevel Highest -Description 'MRR 固定后端重启；不接受网页参数。' | Out-Null
    Write-Output '任务已注册（未执行）。确认 ACL、服务账号运行权限和维护窗口后，再启用 mrr.backend.restart.enabled=true。'
}
