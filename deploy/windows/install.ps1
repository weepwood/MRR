[CmdletBinding()]
param(
    [string]$Root = 'C:\MRR',
    [string]$WinSWPath,

    [string]$NginxPath,

    [Parameter(Mandatory = $true)]
    [string]$JavaHome,

    [switch]$Force
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

function Assert-Administrator {
    $identity = [Security.Principal.WindowsIdentity]::GetCurrent()
    $principal = [Security.Principal.WindowsPrincipal]::new($identity)
    if (-not $principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) {
        throw '请以管理员身份运行 PowerShell。'
    }
}

function Assert-BundledRuntimeChecksums {
    param(
        [Parameter(Mandatory = $true)][string]$ChecksumPath
    )

    if (-not (Test-Path -LiteralPath $ChecksumPath -PathType Leaf)) {
        throw "发布包缺少 Nginx 运行时校验清单：$ChecksumPath"
    }

    $runtimeRoot = [IO.Path]::GetFullPath((Split-Path -Parent $ChecksumPath))
    $runtimePrefix = $runtimeRoot.TrimEnd([IO.Path]::DirectorySeparatorChar) + [IO.Path]::DirectorySeparatorChar

    foreach ($line in Get-Content -LiteralPath $ChecksumPath -Encoding UTF8) {
        if ([string]::IsNullOrWhiteSpace($line)) { continue }
        if ($line -notmatch '^([a-fA-F0-9]{64})\s+\*?(.+)$') {
            throw "无效的 Nginx 运行时校验行：$line"
        }

        $expected = $Matches[1].ToUpperInvariant()
        $relative = $Matches[2].Trim().TrimStart('.', '/', '\').Replace('/', [IO.Path]::DirectorySeparatorChar)
        $target = [IO.Path]::GetFullPath((Join-Path $runtimeRoot $relative))
        if (-not $target.StartsWith($runtimePrefix, [StringComparison]::OrdinalIgnoreCase)) {
            throw "Nginx 运行时校验路径越界：$relative"
        }
        if (-not (Test-Path -LiteralPath $target -PathType Leaf)) {
            throw "Nginx 运行时文件不存在：$relative"
        }

        $actual = (Get-FileHash -LiteralPath $target -Algorithm SHA256).Hash
        if ($actual -ne $expected) {
            throw "Nginx 运行时 SHA-256 不匹配：$relative"
        }
    }

    Write-Host '包内 Nginx 与 WinSW 运行时校验通过。' -ForegroundColor Green
}

function Write-TemplateIfMissing {
    param(
        [Parameter(Mandatory = $true)][string]$Source,
        [Parameter(Mandatory = $true)][string]$Destination,
        [hashtable]$Tokens = @{},
        [switch]$PreserveExisting,
        [string]$AdditionalContent
    )

    if ((Test-Path -LiteralPath $Destination) -and ($PreserveExisting -or -not $Force)) {
        Write-Host "保留现有文件：$Destination"
        return
    }

    $content = Get-Content -LiteralPath $Source -Raw -Encoding UTF8
    foreach ($entry in $Tokens.GetEnumerator()) {
        $content = $content.Replace("{{$($entry.Key)}}", [string]$entry.Value)
    }

    if ($AdditionalContent) {
        $content = $content.TrimEnd() + "`r`n`r`n" + $AdditionalContent + "`r`n"
    }

    New-Item -ItemType Directory -Path (Split-Path -Parent $Destination) -Force | Out-Null
    Set-Content -LiteralPath $Destination -Value $content -Encoding UTF8
}

function Set-MrrPrivatePathAcl {
    param([Parameter(Mandatory = $true)][string]$Path)

    $target = Get-Item -LiteralPath $Path -Force
    if ($target.Attributes -band [IO.FileAttributes]::ReparsePoint) {
        throw "敏感目录或文件不能是重解析点：$Path"
    }

    $acl = Get-Acl -LiteralPath $Path
    $acl.SetAccessRuleProtection($true, $false)
    $sidType = [Security.Principal.SecurityIdentifier]
    foreach ($rule in $acl.GetAccessRules($true, $false, $sidType)) {
        $acl.PurgeAccessRules($rule.IdentityReference)
    }

    $inheritance = [Security.AccessControl.InheritanceFlags]::None
    if ($target.PSIsContainer) {
        $inheritance = [Security.AccessControl.InheritanceFlags]::ContainerInherit -bor
            [Security.AccessControl.InheritanceFlags]::ObjectInherit
    }
    $admin = [Security.Principal.SecurityIdentifier]::new('S-1-5-32-544')
    $system = [Security.Principal.SecurityIdentifier]::new('S-1-5-18')
    $acl.SetOwner($admin)
    foreach ($identity in @($admin, $system)) {
        $rule = [Security.AccessControl.FileSystemAccessRule]::new(
            $identity, [Security.AccessControl.FileSystemRights]::FullControl, $inheritance,
            [Security.AccessControl.PropagationFlags]::None, [Security.AccessControl.AccessControlType]::Allow)
        $acl.AddAccessRule($rule)
    }
    Set-Acl -LiteralPath $Path -AclObject $acl
}

function New-RandomSecret {
    param([int]$ByteCount = 48)

    $bytes = New-Object byte[] $ByteCount
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    try { $rng.GetBytes($bytes) } finally { $rng.Dispose() }
    # Base64URL：不含 = + /，可直接写入 properties 而无需转义。
    return ([Convert]::ToBase64String($bytes)).TrimEnd('=').Replace('+', '-').Replace('/', '_')
}

function Get-MrrFreshInstallState {
    param([string]$SecretsDir, [string]$SecretsFile)
    $marker = Join-Path $SecretsDir '.admin-bootstrap-pending'
    if (Test-Path -LiteralPath $marker) { return $true }
    if (Test-Path -LiteralPath $SecretsFile) { return $false }
    New-Item -ItemType File -Path $marker -ErrorAction Stop | Out-Null
    return $true
}

function Initialize-MrrAdminBootstrap {
    param(
        [Parameter(Mandatory = $true)][string]$SecretsDir,
        [Parameter(Mandatory = $true)][string]$SecretsFile,
        [Parameter(Mandatory = $true)][bool]$FreshInstall
    )

    $config = Get-Content -LiteralPath $SecretsFile -Raw -Encoding UTF8
    if ($config -match '(?m)^\s*mrr\.bootstrap\.admin-secret-file\s*=') { return }
    $credentialFile = Join-Path $SecretsDir 'initial-admin-password.txt'
    if (-not (Test-Path -LiteralPath $credentialFile)) {
        if (-not $FreshInstall) { return }
        # The parent ACL is already restricted. Do not overwrite an existing credential.
        New-Item -ItemType File -Path $credentialFile -ErrorAction Stop | Out-Null
        Set-MrrPrivatePathAcl -Path $credentialFile
        Set-Content -LiteralPath $credentialFile -Value (New-RandomSecret -ByteCount 24) -Encoding UTF8
    }
    else {
        Set-MrrPrivatePathAcl -Path $credentialFile
    }
    $credential = (Get-Content -LiteralPath $credentialFile -Raw -Encoding UTF8).Trim()
    if ($credential -notmatch '^[A-Za-z0-9_-]{32}$') {
        throw '初始管理员凭据文件不完整，请安全检查后重试；未启动服务。'
    }
    $uriPath = [IO.Path]::GetFullPath($credentialFile).Replace('\', '/')
    if ($uriPath -match '[\r\n]') { throw '初始管理员凭据路径无效。' }
    Add-Content -LiteralPath $SecretsFile -Value "`r`nmrr.bootstrap.admin-secret-file=$uriPath" -Encoding UTF8
    Write-Host '已生成受保护的初始管理员凭据文件；首次改密后请安全删除。'
}

# 模板中的占位值是公开内容。应用内部密钥在安装时直接生成随机值，
# 不依赖运维手工修改；数据库与影像源口令属于外部系统，仍须人工填写真实值。
# 后端启动时同样会拒绝这些占位值（SecretPolicy），两道防线互不依赖。
function Initialize-GeneratedSecrets {
    param([Parameter(Mandatory = $true)][string]$Path)

    $content = Get-Content -LiteralPath $Path -Raw -Encoding UTF8
    $generated = @()
    $placeholders = [ordered]@{
        'JWT_SECRET_KEY'                    = @('CHANGE_ME_WITH_A_LONG_RANDOM_VALUE', 48)
        'mrr.oss.vault.key'                 = @('CHANGE_ME_OSS_VAULT_KEY', 32)
        'aes.secret.key'                    = @('CHANGE_ME_WITH_AT_LEAST_32_BYTES', 24)
        'mrr.integration.clients[0].secret' = @('CHANGE_ME_WITH_A_DIFFERENT_LONG_RANDOM_HMAC_SECRET', 48)
    }
    foreach ($entry in $placeholders.GetEnumerator()) {
        $placeholderLine = "$($entry.Key)=$($entry.Value[0])"
        if ($content.Contains($placeholderLine)) {
            $content = $content.Replace($placeholderLine, "$($entry.Key)=$(New-RandomSecret -ByteCount $entry.Value[1])")
            $generated += $entry.Key
        }
    }

    if ($generated.Count -gt 0) {
        Set-Content -LiteralPath $Path -Value $content -Encoding UTF8
        Write-Host "已自动生成随机密钥：$($generated -join ', ')" -ForegroundColor Green
    }
    if ($content -match 'CHANGE_ME') {
        Write-Warning "$Path 仍包含 CHANGE_ME 占位值（数据库或影像源口令），启动前必须改为真实值。"
    }
}

function Install-WinSWService {
    param(
        [Parameter(Mandatory = $true)][string]$BaseName,
        [Parameter(Mandatory = $true)][string]$TemplatePath,
        [Parameter(Mandatory = $true)][hashtable]$Tokens
    )

    $serviceDir = Join-Path $Root 'ops\services'
    $wrapperExe = Join-Path $serviceDir "$BaseName.exe"
    $wrapperXml = Join-Path $serviceDir "$BaseName.xml"

    Copy-Item -LiteralPath $resolvedWinSW -Destination $wrapperExe -Force
    $xml = Get-Content -LiteralPath $TemplatePath -Raw -Encoding UTF8
    foreach ($entry in $Tokens.GetEnumerator()) {
        $xml = $xml.Replace("{{$($entry.Key)}}", [string]$entry.Value)
    }
    Set-Content -LiteralPath $wrapperXml -Value $xml -Encoding UTF8

    $serviceId = if ($BaseName -eq 'mrr-backend') { 'MRR-Backend' } else { 'MRR-Gateway' }
    if (Get-Service -Name $serviceId -ErrorAction SilentlyContinue) {
        Write-Host "服务已存在，刷新配置：$serviceId"
        & $wrapperExe refresh
        if ($LASTEXITCODE -ne 0) { throw "WinSW refresh 失败：$serviceId" }
    }
    else {
        & $wrapperExe install
        if ($LASTEXITCODE -ne 0) { throw "WinSW install 失败：$serviceId" }
    }
}

Assert-Administrator

$scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$usingBundledWinSW = [string]::IsNullOrWhiteSpace($WinSWPath)
$usingBundledNginx = [string]::IsNullOrWhiteSpace($NginxPath)
if ($usingBundledWinSW -or $usingBundledNginx) {
    Assert-BundledRuntimeChecksums (Join-Path $scriptDir '..\..\runtime\SHA256SUMS')
}
if ($usingBundledWinSW) {
    $WinSWPath = Join-Path $scriptDir '..\..\runtime\winsw\WinSW-x64.exe'
}
if ($usingBundledNginx) {
    $NginxPath = Join-Path $scriptDir '..\..\runtime\nginx'
}

$resolvedWinSW = (Resolve-Path -LiteralPath $WinSWPath).Path
$resolvedNginx = (Resolve-Path -LiteralPath $NginxPath).Path
$resolvedJava = (Resolve-Path -LiteralPath $JavaHome).Path
$javaExe = Join-Path $resolvedJava 'bin\java.exe'

if (-not (Test-Path -LiteralPath $resolvedWinSW -PathType Leaf)) {
    throw "WinSW 文件不存在：$resolvedWinSW"
}
if (-not (Test-Path -LiteralPath $resolvedNginx -PathType Container)) {
    throw "Nginx 目录不存在：$resolvedNginx"
}
if (-not (Test-Path -LiteralPath (Join-Path $resolvedNginx 'nginx.exe') -PathType Leaf)) {
    throw "Nginx 目录中没有 nginx.exe：$resolvedNginx"
}
if (-not (Test-Path -LiteralPath $javaExe -PathType Leaf)) {
    throw "JavaHome 中没有 bin\java.exe：$resolvedJava"
}

$directories = @(
    'config',
    'config\nginx',
    'secrets',
    'releases',
    'staging',
    'packages',
    'current',
    'previous-placeholder',
    'logs\backend',
    'logs\nginx',
    'logs\service',
    'monitoring-data',
    'data\exports',
    'ops\services',
    'runtime',
    'shared',
    'state',
    'backups'
)
foreach ($relative in $directories) {
    New-Item -ItemType Directory -Path (Join-Path $Root $relative) -Force | Out-Null
}
Remove-Item -LiteralPath (Join-Path $Root 'previous-placeholder') -Force -ErrorAction SilentlyContinue

$nginxDestination = Join-Path $Root 'runtime\nginx'
$nginxSourceFull = [IO.Path]::GetFullPath($resolvedNginx).TrimEnd([IO.Path]::DirectorySeparatorChar)
$nginxDestinationFull = [IO.Path]::GetFullPath($nginxDestination).TrimEnd([IO.Path]::DirectorySeparatorChar)
$nginxSourceIsDestination = $nginxSourceFull.Equals($nginxDestinationFull, [StringComparison]::OrdinalIgnoreCase)

if ($nginxSourceIsDestination) {
    Write-Host "使用目标安装目录中已存在的包内 Nginx：$nginxDestination"
}
else {
    if ((Test-Path -LiteralPath $nginxDestination) -and $Force) {
        Remove-Item -LiteralPath $nginxDestination -Recurse -Force
    }
    if (-not (Test-Path -LiteralPath $nginxDestination)) {
        Copy-Item -LiteralPath $resolvedNginx -Destination $nginxDestination -Recurse -Force
    }
    else {
        Write-Host "保留现有 Nginx：$nginxDestination"
    }
}

$rootUri = $Root.Replace('\', '/')
$templateTokens = @{
    'MRR_ROOT'     = $Root
    'MRR_URI_ROOT' = $rootUri
}

Write-TemplateIfMissing `
    -Source (Join-Path $scriptDir 'templates\application-prod.template.properties') `
    -Destination (Join-Path $Root 'config\application-prod.properties') `
    -Tokens $templateTokens -PreserveExisting `
    -AdditionalContent ('archive.export.temp-directory=${ARCHIVE_EXPORT_TEMP_DIRECTORY:' + $rootUri + '/data/exports}')
# 敏感配置只允许 Administrators 和 SYSTEM 访问。MRR-Backend 默认以 LocalSystem 运行。
$secretsPath = Join-Path $Root 'secrets'
Set-MrrPrivatePathAcl -Path $secretsPath
$secretsFile = Join-Path $secretsPath 'application-secrets.properties'
$freshSecretsFile = Get-MrrFreshInstallState -SecretsDir $secretsPath -SecretsFile $secretsFile
if (Test-Path -LiteralPath $secretsFile) {
    Set-MrrPrivatePathAcl -Path $secretsFile
}

Write-TemplateIfMissing `
    -Source (Join-Path $scriptDir 'templates\application-secrets.properties') `
    -Destination (Join-Path $Root 'secrets\application-secrets.properties') -PreserveExisting
Initialize-GeneratedSecrets -Path (Join-Path $Root 'secrets\application-secrets.properties')
Initialize-MrrAdminBootstrap -SecretsDir $secretsPath -SecretsFile $secretsFile -FreshInstall $freshSecretsFile
if ($freshSecretsFile) {
    Remove-Item -LiteralPath (Join-Path $secretsPath '.admin-bootstrap-pending') -ErrorAction Stop
}
Write-TemplateIfMissing `
    -Source (Join-Path $scriptDir 'templates\nginx.conf') `
    -Destination (Join-Path $Root 'config\nginx\nginx.conf') `
    -Tokens $templateTokens
Write-TemplateIfMissing `
    -Source (Join-Path $scriptDir 'templates\frontend-mode-embedded.inc') `
    -Destination (Join-Path $Root 'config\nginx\frontend-mode.inc') `
    -Tokens $templateTokens
Write-TemplateIfMissing `
    -Source (Join-Path $scriptDir 'templates\proxy.inc') `
    -Destination (Join-Path $Root 'config\nginx\proxy.inc')
# 安全响应头片段：location 内的 add_header 会覆盖继承，因此该片段被 server 级与
# 各 add_header location 共同 include，必须与 nginx.conf 一同落盘。
Write-TemplateIfMissing `
    -Source (Join-Path $scriptDir 'templates\security-headers.inc') `
    -Destination (Join-Path $Root 'config\nginx\security-headers.inc')
Write-TemplateIfMissing `
    -Source (Join-Path $scriptDir 'templates\maintenance.html') `
    -Destination (Join-Path $Root 'shared\maintenance.html')

Set-Content -LiteralPath (Join-Path $Root 'config\nginx\maintenance.inc') -Value "# maintenance disabled`r`n" -Encoding ASCII
Set-Content -LiteralPath (Join-Path $Root 'shared\healthz.txt') -Value "ok`r`n" -Encoding ASCII
Copy-Item -LiteralPath (Join-Path $scriptDir 'mrrctl.ps1') -Destination (Join-Path $Root 'ops\mrrctl.ps1') -Force
Copy-Item -LiteralPath (Join-Path $scriptDir 'nginxctl.ps1') -Destination (Join-Path $Root 'ops\nginxctl.ps1') -Force
Copy-Item -LiteralPath (Join-Path $scriptDir 'rotate-nginx-logs.ps1') -Destination (Join-Path $Root 'ops\rotate-nginx-logs.ps1') -Force
Copy-Item -LiteralPath (Join-Path $scriptDir 'nginx-control.cmd') -Destination (Join-Path $Root 'ops\nginx-control.cmd') -Force
Copy-Item -LiteralPath (Join-Path $scriptDir 'mrr-manager.ps1') -Destination (Join-Path $Root 'ops\mrr-manager.ps1') -Force
Copy-Item -LiteralPath (Join-Path $scriptDir 'MRR-Manager.cmd') -Destination (Join-Path $Root 'ops\MRR-Manager.cmd') -Force
Copy-Item -LiteralPath (Join-Path $scriptDir 'MRR-Manager.cmd') -Destination (Join-Path $Root 'ops\MRR-管理中心.cmd') -Force

# 导出临时目录保存完整病案 ZIP/PDF，同样只允许 Administrators 与 SYSTEM 访问。
$exportsPath = Join-Path $Root 'data\exports'
Set-MrrPrivatePathAcl -Path $exportsPath

$tokens = @{
    'MRR_ROOT'     = $Root
    'MRR_URI_ROOT' = $rootUri
    'JAVA_EXE'     = $javaExe
    'NGINX_EXE'    = (Join-Path $nginxDestination 'nginx.exe')
    'NGINX_HOME'   = $nginxDestination
    'NGINX_CONFIG' = (Join-Path $Root 'config\nginx\nginx.conf')
}

Install-WinSWService `
    -BaseName 'mrr-backend' `
    -TemplatePath (Join-Path $scriptDir 'services\mrr-backend.xml') `
    -Tokens $tokens
Install-WinSWService `
    -BaseName 'mrr-gateway' `
    -TemplatePath (Join-Path $scriptDir 'services\mrr-gateway.xml') `
    -Tokens $tokens

$nginxExe = Join-Path $nginxDestination 'nginx.exe'
& $nginxExe -p $nginxDestination -c (Join-Path $Root 'config\nginx\nginx.conf') -t
if ($LASTEXITCODE -ne 0) {
    throw 'Nginx 配置校验失败。请修复后再启动服务。'
}

# Nginx 入口日志轮转：每天 03:20 由 SYSTEM 运行固定脚本，短暂停止网关完成归档。
# 任务动作只包含安装目录内的固定脚本与 -Root 参数，不接受任何外部输入。
$logTaskName = 'MRR-Nginx-Log-Rotation'
$existingLogTask = Get-ScheduledTask -TaskName $logTaskName -TaskPath '\' -ErrorAction SilentlyContinue
if ($existingLogTask) {
    Write-Host "保留现有 Nginx 日志轮转任务：$logTaskName"
}
else {
    $powerShell = Join-Path $env:SystemRoot 'System32\WindowsPowerShell\v1.0\powershell.exe'
    $rotateScript = Join-Path $Root 'ops\rotate-nginx-logs.ps1'
    $logTaskArgs = '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + $rotateScript + '" -Root "' + $Root + '"'
    $logTaskAction = New-ScheduledTaskAction -Execute $powerShell -Argument $logTaskArgs
    $logTaskTrigger = New-ScheduledTaskTrigger -Daily -At '03:20'
    $logTaskSettings = New-ScheduledTaskSettingsSet -MultipleInstances IgnoreNew -ExecutionTimeLimit (New-TimeSpan -Minutes 10)
    Register-ScheduledTask -TaskName $logTaskName -TaskPath '\' -Action $logTaskAction -Trigger $logTaskTrigger -Settings $logTaskSettings -User 'SYSTEM' -RunLevel Highest -Description 'MRR Nginx 入口日志每日归档与保留期清理。' | Out-Null
    Write-Host "已注册 Nginx 日志轮转任务：$logTaskName（每日 03:20）"
}

Write-Host ''
Write-Host 'MRR Windows 运维环境安装完成。' -ForegroundColor Green
Write-Host "1. 编辑 $Root\config\application-prod.properties"
Write-Host "2. 编辑 $Root\secrets\application-secrets.properties（JWT/AES/HMAC 已随机生成；数据库与影像源口令须填写真实值，AES 密钥需同步给使用加密身份证查询的外部系统）"
if (Test-Path -LiteralPath (Join-Path $secretsPath 'initial-admin-password.txt')) {
    Write-Host "   首次安装的管理员临时口令位于受保护的 $Root\secrets\initial-admin-password.txt，首次登录后必须改密并安全删除文件。"
}
Write-Host "3. 将发布包放入 $Root\packages"
Write-Host "4. 执行：$Root\ops\mrrctl.ps1 deploy <发布包路径>"
Write-Host "5. 默认使用 JAR 内嵌前端；可执行 mrrctl.ps1 frontend external 临时切回外置前端。"
Write-Host "6. Nginx 控制：$Root\ops\nginx-control.cmd status|start|stop|restart|reload|test|pause|resume"
Write-Host "7. 一键管理中心：双击 $Root\ops\MRR-管理中心.cmd（或 MRR-Manager.cmd）"
Write-Host "8. Nginx 入口日志每日 03:20 自动归档（任务 $logTaskName）；可手动执行 $Root\ops\rotate-nginx-logs.ps1"
