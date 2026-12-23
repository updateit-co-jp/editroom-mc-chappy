$ErrorActionPreference = "Stop"
$Root = Resolve-Path (Join-Path $PSScriptRoot "..")
$Build = Join-Path $Root ".standalone-build"
$CoreSrc = Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.core/src"
$SmokeSrc = Join-Path $Root "standalone/smoke/SmokeTestMain.java"
$RuntimeTestSrc = Join-Path $Root "standalone/smoke/RuntimeInstallerTestMain.java"
$BunRuntimeTestSrc = Join-Path $Root "standalone/smoke/BunRuntimeInstallerTestMain.java"
$ContextModeTestSrc = Join-Path $Root "standalone/smoke/ContextModeInstructionsTestMain.java"
$AgentsMdTestSrc = Join-Path $Root "standalone/smoke/AgentsMdSupportTestMain.java"
$DiffReviewTestSrc = Join-Path $Root "standalone/smoke/UnifiedDiffReviewTestMain.java"
$RateLimitTestSrc = Join-Path $Root "standalone/smoke/RateLimitSupportTestMain.java"
$ExitDiagnosticsTestSrc = Join-Path $Root "standalone/smoke/JsonRpcExitDiagnosticsTestMain.java"
$ProjectScopeTestSrc = Join-Path $Root "standalone/smoke/ProjectScopeTestMain.java"
$ProjectScopeSecurityTestSrc = Join-Path $Root "standalone/smoke/ProjectScopeSecurityTestMain.java"
$WorkspaceReadSecurityTestSrc = Join-Path $Root "standalone/smoke/WorkspaceReadSecurityTestMain.java"
$WorkspaceEditToolsTestSrc = Join-Path $Root "standalone/smoke/WorkspaceEditToolsTestMain.java"
$MiniJsonAdversarialTestSrc = Join-Path $Root "standalone/smoke/MiniJsonAdversarialTestMain.java"
$JsonRpcAdversarialTestSrc = Join-Path $Root "standalone/smoke/JsonRpcAdversarialLimitsTestMain.java"
$JsonRpcOverloadPolicySrc = Join-Path $Root "standalone/smoke/JsonRpcOverloadRetryPolicyTestMain.java"
$DiskMaintenanceTestSrc = Join-Path $Root "standalone/smoke/CodexDiskMaintenanceTestMain.java"
$ForkPointsTestSrc = Join-Path $Root "standalone/smoke/ThreadForkPointsTestMain.java"
$QueuedWriteTestSrc = Join-Path $Root "standalone/smoke/JsonRpcExpiredQueuedWriteTestMain.java"
$RealClientTestSrc = Join-Path $Root "standalone/smoke/CodexRealClientControlPlaneTestMain.java"
$ThreadDetailsTestSrc = Join-Path $Root "standalone/smoke/ThreadDetailsTestMain.java"
$HistoryArchiveTestSrc = Join-Path $Root "standalone/smoke/ThreadHistoryArchiveTestMain.java"
$ApprovalSummaryTestSrc = Join-Path $Root "standalone/smoke/ApprovalSummaryTestMain.java"
$StdioLifecycleTestSrc = Join-Path $Root "standalone/smoke/JsonRpcStdioLifecycleTestMain.java"
$Mock = Join-Path $Root "standalone/mock-app-server.py"
$Generated = Join-Path $Root "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/dto/generated/ProtocolDtos.java"
$GeneratedCheck = Join-Path $Build "ProtocolDtos.java"

Remove-Item -Recurse -Force $Build -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force (Join-Path $Build "classes") | Out-Null
python (Join-Path $Root "tools/generate-protocol-dtos.py") `
  --schema (Join-Path $Root "protocol/schema/codex-eclipse-selected.schema.json") `
  --upstream-schema (Join-Path $Root "standalone/schema-fixture") `
  --output $GeneratedCheck
if ($LASTEXITCODE -ne 0) { throw "DTO generation or upstream validation failed" }
if ((Get-FileHash $Generated -Algorithm SHA256).Hash -ne (Get-FileHash $GeneratedCheck -Algorithm SHA256).Hash) {
  throw "Generated ProtocolDtos.java is stale. Run tools/generate-protocol-dtos.ps1."
}
$Sources = Get-ChildItem -Recurse -Filter *.java $CoreSrc | ForEach-Object { $_.FullName }
& javac --release 21 -encoding UTF-8 -Xlint:all -Werror -d (Join-Path $Build "classes") @Sources $SmokeSrc $RuntimeTestSrc $BunRuntimeTestSrc $ContextModeTestSrc $AgentsMdTestSrc $DiffReviewTestSrc $RateLimitTestSrc $ExitDiagnosticsTestSrc $ProjectScopeTestSrc $ProjectScopeSecurityTestSrc $WorkspaceReadSecurityTestSrc $WorkspaceEditToolsTestSrc $MiniJsonAdversarialTestSrc $JsonRpcAdversarialTestSrc $JsonRpcOverloadPolicySrc $DiskMaintenanceTestSrc $ForkPointsTestSrc $QueuedWriteTestSrc $RealClientTestSrc $StdioLifecycleTestSrc $ThreadDetailsTestSrc $HistoryArchiveTestSrc $ApprovalSummaryTestSrc (Join-Path $Root "standalone/smoke/SvnRequestParserTestMain.java") (Join-Path $Root "standalone/smoke/SvnCliInstallerTestMain.java") (Join-Path $Root "standalone/smoke/SvnSystemExecutableTestMain.java")
if ($LASTEXITCODE -ne 0) { throw "javac failed" }
& java -cp (Join-Path $Build "classes") SmokeTestMain $Mock
if ($LASTEXITCODE -ne 0) { throw "smoke test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.RuntimeInstallerTestMain
if ($LASTEXITCODE -ne 0) { throw "runtime installer test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.BunRuntimeInstallerTestMain
if ($LASTEXITCODE -ne 0) { throw "Bun runtime installer test failed" }

& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.ContextModeInstructionsTestMain
if ($LASTEXITCODE -ne 0) { throw "context-mode instruction test failed" }

& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.AgentsMdSupportTestMain
if ($LASTEXITCODE -ne 0) { throw "AGENTS.md instruction test failed" }

& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.UnifiedDiffReviewTestMain
if ($LASTEXITCODE -ne 0) { throw "unified diff review test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.RateLimitSupportTestMain
if ($LASTEXITCODE -ne 0) { throw "rate-limit support test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.JsonRpcExitDiagnosticsTestMain
if ($LASTEXITCODE -ne 0) { throw "JSON-RPC exit diagnostics test failed" }

& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.ProjectScopeTestMain
if ($LASTEXITCODE -ne 0) { throw "project scope test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.ProjectScopeSecurityTestMain
if ($LASTEXITCODE -ne 0) { throw "project scope security test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.WorkspaceReadSecurityTestMain
if ($LASTEXITCODE -ne 0) { throw "workspace read and Windows approval security test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.WorkspaceEditToolsTestMain
if ($LASTEXITCODE -ne 0) { throw "workspace edit tools test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.MiniJsonAdversarialTestMain
if ($LASTEXITCODE -ne 0) { throw "MiniJson adversarial test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.JsonRpcAdversarialLimitsTestMain
if ($LASTEXITCODE -ne 0) { throw "JSON-RPC adversarial limits test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.JsonRpcOverloadRetryPolicyTestMain
if ($LASTEXITCODE -ne 0) { throw "JSON-RPC overload retry policy test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.CodexDiskMaintenanceTestMain
if ($LASTEXITCODE -ne 0) { throw "Codex disk maintenance test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.ThreadForkPointsTestMain
if ($LASTEXITCODE -ne 0) { throw "Fork point parser regression failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.JsonRpcExpiredQueuedWriteTestMain
if ($LASTEXITCODE -ne 0) { throw "Expired queued JSON-RPC test failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.JsonRpcStdioLifecycleTestMain
if ($LASTEXITCODE -ne 0) { throw "JSON-RPC stdio lifecycle tests failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.CodexRealClientControlPlaneTestMain --mock $Mock
if ($LASTEXITCODE -ne 0) { throw "Java client control plane test failed" }

& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.ThreadDetailsTestMain (Join-Path $Root "standalone/history/mock-history-server.py")
if ($LASTEXITCODE -ne 0) { throw "Full history regression failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.ThreadHistoryArchiveTestMain
if ($LASTEXITCODE -ne 0) { throw "History index regression failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.ApprovalSummaryTestMain
if ($LASTEXITCODE -ne 0) { throw "Approval summary regression failed" }

& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.svn.SvnRequestParserTestMain
if ($LASTEXITCODE -ne 0) { throw "SVN request security tests failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.svn.SvnCliInstallerTestMain
if ($LASTEXITCODE -ne 0) { throw "SVN installer tests failed" }
& java -cp (Join-Path $Build "classes") jp.updateit.editroom.mcchappy.core.svn.SvnSystemExecutableTestMain
if ($LASTEXITCODE -ne 0) { throw "SVN system executable detection tests failed" }
