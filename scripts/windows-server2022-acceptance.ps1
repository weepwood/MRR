[CmdletBinding()]
param(
    [string]$OutputDirectory = "C:\MRR-Acceptance\windows-server2022",
    [string]$MrrRoot = "C:\MRR",
    [string]$BaseUrl = "http://127.0.0.1",
    [switch]$HttpProbe,
    [int]$MinFreeGiB = 10
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

function New-Check([string]$Name, [string]$State, [string]$Detail) {
    [pscustomobject]@{
        name = $Name
        state = $State
        detail = $Detail
    }
}

function Safe-Text([object]$Value) {
    if ($null -eq $Value) { return "" }
    return [string]$Value
}

New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$checks = [System.Collections.Generic.List[object]]::new()
$started = (Get-Date).ToUniversalTime().ToString("o")

$os = Get-CimInstance Win32_OperatingSystem
$osIs2022 = ($os.Caption -match "Windows Server 2022") -and ([int]$os.BuildNumber -ge 20348)
if ($osIs2022) {
    $checks.Add((New-Check "windows-server-2022" "PASS" "$($os.Caption), build $($os.BuildNumber)"))
} else {
    $checks.Add((New-Check "windows-server-2022" "BLOCKED" "$($os.Caption), build $($os.BuildNumber)"))
}

$ps = $PSVersionTable.PSVersion
if ($ps.Major -ge 5) {
    $checks.Add((New-Check "powershell" "PASS" "$($ps)"))
} else {
    $checks.Add((New-Check "powershell" "FAIL" "$($ps)"))
}

if (Test-Path -LiteralPath $MrrRoot -PathType Container) {
    $checks.Add((New-Check "mrr-root" "PASS" $MrrRoot))
} else {
    $checks.Add((New-Check "mrr-root" "BLOCKED" "目录不存在，未创建或修改目录"))
}

$qualifier = (Split-Path -Path $MrrRoot -Qualifier).TrimEnd(":")
$drive = if ($qualifier) { Get-PSDrive -Name $qualifier -ErrorAction SilentlyContinue } else { $null }
if ($null -ne $drive) {
    $freeGiB = [math]::Round($drive.Free / 1GB, 2)
    $state = if ($freeGiB -ge $MinFreeGiB) { "PASS" } else { "BLOCKED" }
    $checks.Add((New-Check "disk-free" $state "$freeGiB GiB free, threshold $MinFreeGiB GiB"))
} else {
    $checks.Add((New-Check "disk-free" "BLOCKED" "无法读取目标卷空间"))
}

foreach ($serviceName in @("MRR-Backend", "MRR-Gateway")) {
    $service = Get-Service -Name $serviceName -ErrorAction SilentlyContinue
    if ($null -eq $service) {
        $checks.Add((New-Check "service-$serviceName" "BLOCKED" "服务不存在，未自动注册或修复"))
    } elseif ($service.Status -eq "Running") {
        $checks.Add((New-Check "service-$serviceName" "PASS" "状态为 Running"))
    } else {
        $checks.Add((New-Check "service-$serviceName" "BLOCKED" "状态为 $($service.Status)"))
    }
}

if ($HttpProbe) {
    try {
        $response = Invoke-WebRequest -UseBasicParsing -Uri $BaseUrl -TimeoutSec 10
        $requestId = if ($response.Headers["X-Request-Id"]) { $response.Headers["X-Request-Id"] } else { "" }
        $checks.Add((New-Check "http-entry" "PASS" "HTTP $($response.StatusCode), requestId=$requestId"))
    } catch {
        $checks.Add((New-Check "http-entry" "BLOCKED" "入口探针失败：$($_.Exception.GetType().Name)"))
    }
} else {
    $checks.Add((New-Check "http-entry" "PENDING" "未启用网络探针，现场使用获批入口复核"))
}

$finished = (Get-Date).ToUniversalTime().ToString("o")
$report = [pscustomobject]@{
    schema = "mrr-windows-server2022-acceptance/v1"
    startedAt = $started
    finishedAt = $finished
    host = $env:COMPUTERNAME
    checks = @($checks)
    mutatingActions = @()
    note = "本脚本只读取操作系统、服务、磁盘和可选 HTTP 状态，不启动、停止、安装、迁移或修改服务。"
}
$path = Join-Path $OutputDirectory "windows-server2022-acceptance.json"
$report | ConvertTo-Json -Depth 6 | Set-Content -LiteralPath $path -Encoding UTF8

$states = @($checks | ForEach-Object { $_.state })
if ($states -contains "FAIL") { exit 1 }
if ($states -contains "BLOCKED" -or $states -contains "PENDING") { exit 2 }
exit 0
