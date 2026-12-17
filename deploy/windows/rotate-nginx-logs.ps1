# MRR Nginx 入口日志轮转。
#
# Windows 上的 Nginx 会持续持有日志文件句柄（不含删除共享），运行期间无法重命名
# access.log / access-audit.jsonl / error.log。因此本脚本短暂停止 MRR-Gateway，
# 只做文件移动，随即启动网关，然后再压缩归档并按保留天数与归档总量上限清理。
# 停止窗口通常为 1-3 秒；计划任务默认在每日 03:20 执行。
[CmdletBinding()]
param(
    [string]$Root = 'C:\MRR',
    [ValidateRange(1, 3650)]
    [int]$RetentionDays = 30,
    [long]$MaxArchiveBytes = 2147483648
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'

$GatewayService = 'MRR-Gateway'
$LogDir = Join-Path $Root 'logs\nginx'
$ArchiveDir = Join-Path $LogDir 'archive'
$RotateLog = Join-Path $Root 'logs\service\nginx-log-rotate.log'
$LogNames = @('access.log', 'access-audit.jsonl', 'error.log')

function Write-RotateLog {
    param([Parameter(Mandatory)][string]$Message)
    $line = '{0} {1}' -f (Get-Date).ToString('yyyy-MM-dd HH:mm:ss'), $Message
    try {
        $parent = Split-Path -Parent $RotateLog
        if (-not (Test-Path -LiteralPath $parent -PathType Container)) {
            New-Item -ItemType Directory -Path $parent -Force | Out-Null
        }
        if ((Test-Path -LiteralPath $RotateLog -PathType Leaf) -and
            ((Get-Item -LiteralPath $RotateLog).Length -gt 1MB)) {
            Set-Content -LiteralPath $RotateLog -Value $line -Encoding UTF8
            return
        }
        Add-Content -LiteralPath $RotateLog -Value $line -Encoding UTF8
    }
    catch {
        Write-Warning "无法写入日志轮转记录：$($_.Exception.Message)"
    }
}

function Wait-GatewayState {
    param(
        [Parameter(Mandatory)][ValidateSet('Running', 'Stopped')][string]$Expected,
        [int]$TimeoutSeconds = 30
    )
    $deadline = (Get-Date).AddSeconds($TimeoutSeconds)
    do {
        $service = Get-Service -Name $GatewayService -ErrorAction SilentlyContinue
        if ($service -and [string]$service.Status -eq $Expected) { return $true }
        Start-Sleep -Milliseconds 500
    } while ((Get-Date) -lt $deadline)
    return $false
}

function Compress-RotatedFile {
    param([Parameter(Mandatory)][string]$Path)
    $target = $Path + '.gz'
    $sourceStream = [IO.File]::Open($Path, [IO.FileMode]::Open, [IO.FileAccess]::Read, [IO.FileShare]::None)
    try {
        $targetStream = [IO.File]::Create($target)
        try {
            $gzip = [IO.Compression.GZipStream]::new($targetStream, [IO.Compression.CompressionLevel]::Optimal)
            try { $sourceStream.CopyTo($gzip) } finally { $gzip.Dispose() }
        }
        finally { $targetStream.Dispose() }
    }
    finally { $sourceStream.Dispose() }
    Remove-Item -LiteralPath $Path -Force
}

if ($MaxArchiveBytes -le 0) {
    throw 'MaxArchiveBytes 必须大于 0。'
}
if (-not (Test-Path -LiteralPath $LogDir -PathType Container)) {
    Write-RotateLog "跳过：日志目录不存在 $LogDir"
    return
}

$pending = @()
foreach ($name in $LogNames) {
    $path = Join-Path $LogDir $name
    if ((Test-Path -LiteralPath $path -PathType Leaf) -and
        ((Get-Item -LiteralPath $path).Length -gt 0)) {
        $pending += $name
    }
}
if ($pending.Count -eq 0) {
    return
}

$service = Get-Service -Name $GatewayService -ErrorAction SilentlyContinue
$wasRunning = $false
if ($service -and [string]$service.Status -eq 'Running') {
    $wasRunning = $true
    Stop-Service -Name $GatewayService
    if (-not (Wait-GatewayState -Expected 'Stopped')) {
        throw '等待 Nginx 网关停止超时，放弃本次日志轮转。'
    }
}

$stamp = (Get-Date).ToString('yyyyMMdd-HHmmss')
$moved = @()
try {
    New-Item -ItemType Directory -Path $ArchiveDir -Force | Out-Null
    foreach ($name in $pending) {
        $path = Join-Path $LogDir $name
        $target = Join-Path $ArchiveDir ("{0}.{1}" -f $name, $stamp)
        Move-Item -LiteralPath $path -Destination $target -Force
        $moved += $target
    }
}
finally {
    if ($wasRunning) {
        Start-Service -Name $GatewayService
        if (-not (Wait-GatewayState -Expected 'Running')) {
            Write-RotateLog '错误：日志移出后 Nginx 网关启动超时，请立即检查 MRR-Gateway 服务。'
            throw 'Nginx 网关启动超时，请立即检查 MRR-Gateway 服务。'
        }
    }
}

$compressed = 0
foreach ($file in $moved) {
    try {
        Compress-RotatedFile -Path $file
        $compressed++
    }
    catch {
        Write-RotateLog ("警告：压缩归档失败 {0}：{1}" -f (Split-Path -Leaf $file), $_.Exception.Message)
    }
}

# 先按保留天数清理，再按归档总量上限从最旧文件开始删除。
$cutoff = (Get-Date).ToUniversalTime().AddDays(-$RetentionDays)
foreach ($file in @(Get-ChildItem -LiteralPath $ArchiveDir -File -ErrorAction SilentlyContinue)) {
    if ($file.LastWriteTimeUtc -lt $cutoff) {
        Remove-Item -LiteralPath $file.FullName -Force -ErrorAction SilentlyContinue
    }
}
$remaining = @(Get-ChildItem -LiteralPath $ArchiveDir -File -ErrorAction SilentlyContinue | Sort-Object LastWriteTimeUtc)
$total = [long]0
foreach ($file in $remaining) { $total += [long]$file.Length }
foreach ($file in $remaining) {
    if ($total -le $MaxArchiveBytes) { break }
    $total -= [long]$file.Length
    Remove-Item -LiteralPath $file.FullName -Force -ErrorAction SilentlyContinue
}

$final = @(Get-ChildItem -LiteralPath $ArchiveDir -File -ErrorAction SilentlyContinue)
$finalBytes = [long]0
foreach ($file in $final) { $finalBytes += [long]$file.Length }
Write-RotateLog ("轮转完成：移出 {0} 个，压缩 {1} 个，归档剩余 {2} 个，共 {3} 字节" -f $moved.Count, $compressed, $final.Count, $finalBytes)
