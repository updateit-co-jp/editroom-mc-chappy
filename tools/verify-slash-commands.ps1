$ErrorActionPreference = "Stop"
$Root = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$Build = Join-Path $Root ".slash-command-build"
Remove-Item -Recurse -Force $Build -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force (Join-Path $Build "classes") | Out-Null

& javac --release 21 -encoding UTF-8 -Xlint:all -Werror `
  -d (Join-Path $Build "classes") `
  (Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SlashCommandSupport.java") `
  (Join-Path $Root "standalone/smoke/SlashCommandSupportTestMain.java")
if ($LASTEXITCODE -ne 0) { throw "slash command support compile failed" }

& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.ui.SlashCommandSupportTestMain
if ($LASTEXITCODE -ne 0) { throw "slash command support test failed" }
