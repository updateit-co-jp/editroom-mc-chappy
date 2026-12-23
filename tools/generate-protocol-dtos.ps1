$ErrorActionPreference = "Stop"
$Root = Resolve-Path (Join-Path $PSScriptRoot "..")
$Arguments = @(
  (Join-Path $Root "tools/generate-protocol-dtos.py"),
  "--schema", (Join-Path $Root "protocol/schema/codex-eclipse-selected.schema.json"),
  "--output", (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/dto/generated/ProtocolDtos.java")
)
$Upstream = Join-Path $Root "protocol/schema/upstream"
if (Test-Path $Upstream) {
  $Arguments += @("--upstream-schema", $Upstream)
}
python @Arguments
if ($LASTEXITCODE -ne 0) { throw "DTO generation failed" }
