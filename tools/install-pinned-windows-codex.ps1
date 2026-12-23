# Windows x64 CI installer for the pinned Codex CLI 0.163.0.
# The npm release has been reported missing its Windows optional binary;
# use the official GitHub release asset, with a fixed SHA-256 digest.
$ErrorActionPreference = 'Stop'
$Version = '0.163.0'
$ExpectedSha256 = '2692c8c7bb2cf8b0aefe638741fc90236f4b824c59578ce84994f9de58200993'
$Asset = 'codex-x86_64-pc-windows-msvc.exe'
$Uri = "https://github.com/openai/codex/releases/download/rust-v$Version/$Asset"

if (-not [Environment]::Is64BitOperatingSystem -or
    [Environment]::GetEnvironmentVariable('PROCESSOR_ARCHITECTURE') -notin @('AMD64', 'x86_64')) {
    throw 'The pinned native Codex artifact in this workflow requires Windows x64.'
}
$InstallDir = Join-Path $env:RUNNER_TEMP 'codex-cli-pinned'
New-Item -ItemType Directory -Force -Path $InstallDir | Out-Null
$Binary = Join-Path $InstallDir 'codex.exe'
Invoke-WebRequest -Uri $Uri -OutFile $Binary -MaximumRedirection 10
$ActualSha256 = (Get-FileHash -Path $Binary -Algorithm SHA256).Hash.ToLowerInvariant()
if ($ActualSha256 -ne $ExpectedSha256) {
    Remove-Item -LiteralPath $Binary -Force -ErrorAction SilentlyContinue
    throw "Official Codex CLI binary failed SHA-256 verification: $ActualSha256"
}
$Reported = (& $Binary --version 2>&1 | Out-String).Trim()
if ($LASTEXITCODE -ne 0 -or $Reported -notmatch '(^|\s)0\.163\.0(\s|$)') {
    throw "Unexpected Codex CLI executable or version: $Reported"
}
if ($env:GITHUB_PATH) {
    Add-Content -Path $env:GITHUB_PATH -Value $InstallDir -Encoding utf8
}
$env:PATH = "$InstallDir$([IO.Path]::PathSeparator)$env:PATH"
Write-Host "Validated native Codex CLI ${Version}: $Binary"
