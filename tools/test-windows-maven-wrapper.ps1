#Requires -Version 5.1
# Windows-only integration smoke test for mvnw.cmd. Uses a local fake Maven
# launcher so command parsing, exit status, and argument forwarding can be
# checked without downloading Maven.
$ErrorActionPreference = 'Stop'
$root = [IO.Path]::GetFullPath((Join-Path $PSScriptRoot '..'))
$testRoot = Join-Path ([IO.Path]::GetTempPath()) ('codex wrapper test ' + [guid]::NewGuid().ToString('N'))
$mavenBin = Join-Path $testRoot '.mvn\wrapper\apache-maven-3.9.11\bin'
$logPath = Join-Path $testRoot 'wrapper-arguments.txt'
$originalLog = $env:CODEX_WRAPPER_TEST_LOG

# Verify Git's checkout policy and the exact bytes that CMD.EXE receives.
# A green PowerShell syntax check is not sufficient for LF-only batch files.
$attributes = Get-Content -LiteralPath (Join-Path $root '.gitattributes') -Raw
if ($attributes -notmatch '(?m)^\*\.cmd\s+text\s+eol=crlf\s*$' -or
    $attributes -notmatch '(?m)^\*\.bat\s+text\s+eol=crlf\s*$') {
    throw 'Missing CRLF checkout rules for Windows batch files in .gitattributes.'
}
foreach ($relativePath in @('mvnw.cmd', 'build.cmd', 'standalone\mock-codex.cmd')) {
    $batchPath = Join-Path $root $relativePath
    if (-not (Test-Path -LiteralPath $batchPath -PathType Leaf)) {
        throw "Windows batch file not found: $relativePath"
    }
    $batchText = [Text.Encoding]::ASCII.GetString([IO.File]::ReadAllBytes($batchPath))
    if (-not $batchText.Contains("`r`n") -or $batchText -match '(?<!\r)\n') {
        throw "$relativePath must have CRLF line endings (not LF-only or mixed)."
    }
}

function Assert-MavenArgs([string]$label) {
    $lines = @(Get-Content -LiteralPath $logPath)
    if ($lines.Count -ne 2) {
        throw "$label did not invoke Maven exactly once (lines: $($lines.Count))."
    }
    if (-not $lines[0].TrimEnd('\').Equals($testRoot.TrimEnd('\'), [StringComparison]::OrdinalIgnoreCase)) {
        throw "$label did not run Maven at the reactor root: $($lines[0])"
    }
    if ($lines[1] -ne '-B -ntp clean verify') {
        throw "$label corrupted Maven arguments: $($lines[1])"
    }
}

try {
    New-Item -ItemType Directory -Path $mavenBin -Force | Out-Null
    New-Item -ItemType Directory -Path (Join-Path $testRoot 'tools') -Force | Out-Null
    Copy-Item -LiteralPath (Join-Path $root 'mvnw.cmd') -Destination $testRoot
    Copy-Item -LiteralPath (Join-Path $root 'tools\bootstrap-maven.ps1') -Destination (Join-Path $testRoot 'tools')
    # CRLF is part of the regression: native cmd.exe must not be fed LF-only
    # batch files, especially when a script used to contain caret continuations.
    [IO.File]::WriteAllText((Join-Path $mavenBin 'mvn.cmd'),
        "@echo off`r`n> `"%CODEX_WRAPPER_TEST_LOG%`" echo %CD%`r`n>> `"%CODEX_WRAPPER_TEST_LOG%`" echo %*`r`nexit /b 37`r`n",
        [Text.Encoding]::ASCII)
    $env:CODEX_WRAPPER_TEST_LOG = $logPath

    Push-Location $testRoot
    try {
        & $env:ComSpec /d /c 'mvnw.cmd -B -ntp clean verify'
        if ($LASTEXITCODE -ne 37) { throw "cmd.exe: wrong exit code $LASTEXITCODE (expected 37)." }
        Assert-MavenArgs 'cmd.exe'
        Remove-Item -LiteralPath $logPath
    } finally {
        Pop-Location
    }

    Push-Location ([IO.Path]::GetTempPath())
    try {
        & (Join-Path $testRoot 'mvnw.cmd') -B -ntp clean verify
        if ($LASTEXITCODE -ne 37) { throw "PowerShell: wrong exit code $LASTEXITCODE (expected 37)." }
        Assert-MavenArgs 'PowerShell'
    } finally {
        Pop-Location
    }
    Write-Output 'Windows Maven wrapper smoke test: PASS (CMD/PowerShell, args, cwd, exit code)'
} finally {
    $env:CODEX_WRAPPER_TEST_LOG = $originalLog
    Remove-Item -LiteralPath $testRoot -Force -Recurse -ErrorAction SilentlyContinue
}
