[CmdletBinding()]
param(
    [Parameter(Mandatory = $true)]
    [string]$PrinterName,
    [string]$OutputDirectory = "C:\MRR-Acceptance\printer",
    [string]$Fixture,
    [switch]$SendTestPage,
    [string]$ManualEvidenceId,
    [string]$ManualVerifiedBy
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null

function New-Check([string]$Name, [string]$State, [string]$Detail) {
    [pscustomobject]@{ name = $Name; state = $State; detail = $Detail }
}

$started = (Get-Date).ToUniversalTime().ToString("o")
$checks = [System.Collections.Generic.List[object]]::new()
$before = @()
$after = @()
$printer = Get-Printer -Name $PrinterName -ErrorAction SilentlyContinue
if ($null -eq $printer) {
    $checks.Add((New-Check "printer-installed" "BLOCKED" "打印机不存在，未创建或替换打印机"))
} else {
    $checks.Add((New-Check "printer-installed" "PASS" "已找到指定打印机"))
    try {
        $configuration = Get-PrintConfiguration -PrinterName $PrinterName -ErrorAction Stop
        $checks.Add((New-Check "printer-configuration" "PASS" "纸张=$($configuration.PaperSize);方向=$($configuration.Orientation);彩色=$($configuration.Color)"))
    } catch {
        $checks.Add((New-Check "printer-configuration" "BLOCKED" "无法读取打印配置：$($_.Exception.GetType().Name)"))
    }
    $before = @(Get-PrintJob -PrinterName $PrinterName -ErrorAction SilentlyContinue | ForEach-Object {
        [pscustomobject]@{ id = $_.ID; name = $_.DocumentName; state = $_.JobStatus; submitted = $_.SubmittedTime }
    })
}

if ($SendTestPage) {
    if (-not $Fixture -or -not (Test-Path -LiteralPath $Fixture -PathType Leaf)) {
        $checks.Add((New-Check "test-page-submit" "BLOCKED" "必须提供存在的纯文本 Fixture，脚本不会生成业务病案"))
    } elseif ($null -eq $printer) {
        $checks.Add((New-Check "test-page-submit" "BLOCKED" "打印机不可用"))
    } else {
        $marker = Get-Content -LiteralPath $Fixture -Raw -Encoding UTF8
        if ([string]::IsNullOrWhiteSpace($marker)) { throw "打印 Fixture 为空" }
        $marker | Out-Printer -Name $PrinterName
        Start-Sleep -Milliseconds 750
        $after = @(Get-PrintJob -PrinterName $PrinterName -ErrorAction SilentlyContinue | ForEach-Object {
            [pscustomobject]@{ id = $_.ID; name = $_.DocumentName; state = $_.JobStatus; submitted = $_.SubmittedTime }
        })
        $checks.Add((New-Check "test-page-submit" "SENT_TO_QUEUE" "已提交到 Windows 队列，未据此证明实际出纸"))
    }
} else {
    $checks.Add((New-Check "test-page-submit" "PENDING" "未提交测试页。需要现场负责人明确启用 -SendTestPage"))
    if ($null -ne $printer) {
        $after = @(Get-PrintJob -PrinterName $PrinterName -ErrorAction SilentlyContinue | ForEach-Object {
            [pscustomobject]@{ id = $_.ID; name = $_.DocumentName; state = $_.JobStatus; submitted = $_.SubmittedTime }
        })
    }
}

$manualState = if ($ManualEvidenceId -and $ManualVerifiedBy -and $after.Count -ge $before.Count) { "PASS" } else { "PENDING" }
$manualDetail = if ($manualState -eq "PASS") {
    "人工证据=$ManualEvidenceId，复核人=$ManualVerifiedBy"
} else {
    "必须核对实际纸张、顺序、病案标识和照片或签收证据"
}
$checks.Add((New-Check "physical-output" $manualState $manualDetail))

$report = [pscustomobject]@{
    schema = "mrr-windows-printer-acceptance/v1"
    startedAt = $started
    finishedAt = (Get-Date).ToUniversalTime().ToString("o")
    printerName = $PrinterName
    beforeQueue = $before
    afterQueue = $after
    checks = @($checks)
    note = "队列提交不能替代实际出纸验证。不得自动清理、取消或重排现场打印队列。"
}
$report | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath (Join-Path $OutputDirectory "printer-acceptance.json") -Encoding UTF8

if (@($checks | Where-Object state -eq "BLOCKED").Count -gt 0) { exit 2 }
if ($manualState -ne "PASS") { exit 2 }
exit 0
