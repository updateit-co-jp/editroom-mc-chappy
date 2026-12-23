$ErrorActionPreference = "Stop"
$Root = Resolve-Path (Join-Path $PSScriptRoot "..")
$Out = Join-Path $Root "protocol/schema/upstream"
$Projection = Join-Path $Root "protocol/schema/codex-eclipse-selected.schema.json"
$Dto = Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/dto/generated/ProtocolDtos.java"
$Expected = (Get-Content (Join-Path $Root "protocol/codex-version.lock") -Raw).Trim()
$ActualLine = (& codex --version).Trim()
$Actual = ($ActualLine -split '\s+')[-1]

if ($Actual -ne $Expected) {
    throw "Codex version mismatch: expected $Expected, actual $Actual"
}

Remove-Item -Recurse -Force $Out -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $Out | Out-Null
& codex app-server generate-json-schema --out $Out
if ($LASTEXITCODE -ne 0) { throw "Codex schema generation failed" }
python (Join-Path $Root "tools/generate-protocol-dtos.py") `
  --schema $Projection `
  --upstream-schema $Out `
  --output $Dto
if ($LASTEXITCODE -ne 0) { throw "DTO generation or upstream validation failed" }
Write-Host "Generated and validated App Server DTOs for Codex $Actual"
