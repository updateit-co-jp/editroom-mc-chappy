$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
& (Join-Path $Root "tools/verify-all.ps1")
if ($LASTEXITCODE -ne 0) { throw "pre-build verification failed" }
& (Join-Path $Root "mvnw.cmd") -B -ntp clean verify @args
if ($LASTEXITCODE -ne 0) { throw "Tycho build failed" }
python (Join-Path $Root "tools/collect-build-output.py")
if ($LASTEXITCODE -ne 0) { throw "build output collection failed" }
