param(
    [ValidateSet('doctor', 'up', 'status', 'down', 'frontend')][string]$Command = 'doctor',
    [string]$PythonExe = 'python',
    [int]$BackendPort = 0,
    [int]$WebPort = 9200,
    [switch]$SkipBuild
)
$ErrorActionPreference = 'Stop'

if ($Command -eq 'frontend') {
    Push-Location (Join-Path $PSScriptRoot '..\frontend-fantastic-admin')
    try {
        $pin = (Get-Content package.json -Raw | ConvertFrom-Json).packageManager -replace '^pnpm@', ''
        $native = Get-Command pnpm -ErrorAction SilentlyContinue
        if ($native -and ((& pnpm --version | Select-Object -Last 1) -eq $pin)) {
            & pnpm dev:mock
        } elseif ((Get-Command corepack -ErrorAction SilentlyContinue) -and ((& corepack pnpm --version | Select-Object -Last 1) -eq $pin)) {
            & corepack pnpm dev:mock
        } else {
            throw "Install pnpm $pin (Corepack optional)."
        }
        exit $LASTEXITCODE
    } finally {
        Pop-Location
    }
}

$arguments = @('-m', 'scripts.dev', $Command, '--backend-port', "$BackendPort", '--web-port', "$WebPort")
if ($SkipBuild) { $arguments += '--skip-build' }
Push-Location (Split-Path -Parent $PSScriptRoot)
try {
    & $PythonExe @arguments
    exit $LASTEXITCODE
} finally {
    Pop-Location
}
