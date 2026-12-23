#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
BUILD="$ROOT/.standalone-build"
CORE_SRC="$ROOT/plugins/jp.updateit.editroom.mcchappy.core/src"
SMOKE_SRC="$ROOT/standalone/smoke/SmokeTestMain.java"
RUNTIME_TEST_SRC="$ROOT/standalone/smoke/RuntimeInstallerTestMain.java"
BUN_RUNTIME_TEST_SRC="$ROOT/standalone/smoke/BunRuntimeInstallerTestMain.java"
CONTEXT_MODE_TEST_SRC="$ROOT/standalone/smoke/ContextModeInstructionsTestMain.java"
AGENTS_MD_TEST_SRC="$ROOT/standalone/smoke/AgentsMdSupportTestMain.java"
DIFF_REVIEW_TEST_SRC="$ROOT/standalone/smoke/UnifiedDiffReviewTestMain.java"
RATE_LIMIT_TEST_SRC="$ROOT/standalone/smoke/RateLimitSupportTestMain.java"
EXIT_DIAGNOSTICS_TEST_SRC="$ROOT/standalone/smoke/JsonRpcExitDiagnosticsTestMain.java"
PROJECT_SCOPE_TEST_SRC="$ROOT/standalone/smoke/ProjectScopeTestMain.java"
PROJECT_SCOPE_SECURITY_TEST_SRC="$ROOT/standalone/smoke/ProjectScopeSecurityTestMain.java"
WORKSPACE_READ_SECURITY_TEST_SRC="$ROOT/standalone/smoke/WorkspaceReadSecurityTestMain.java"
WORKSPACE_EDIT_TOOLS_TEST_SRC="$ROOT/standalone/smoke/WorkspaceEditToolsTestMain.java"
MINI_JSON_ADVERSARIAL_TEST_SRC="$ROOT/standalone/smoke/MiniJsonAdversarialTestMain.java"
JSON_RPC_ADVERSARIAL_TEST_SRC="$ROOT/standalone/smoke/JsonRpcAdversarialLimitsTestMain.java"
JSON_RPC_OVERLOAD_POLICY_SRC="$ROOT/standalone/smoke/JsonRpcOverloadRetryPolicyTestMain.java"
DISK_MAINTENANCE_TEST_SRC="$ROOT/standalone/smoke/CodexDiskMaintenanceTestMain.java"
FORK_POINTS_TEST_SRC="$ROOT/standalone/smoke/ThreadForkPointsTestMain.java"
QUEUED_WRITE_TEST_SRC="$ROOT/standalone/smoke/JsonRpcExpiredQueuedWriteTestMain.java"
REAL_CLIENT_TEST_SRC="$ROOT/standalone/smoke/CodexRealClientControlPlaneTestMain.java"
THREAD_DETAILS_TEST_SRC="$ROOT/standalone/smoke/ThreadDetailsTestMain.java"
HISTORY_ARCHIVE_TEST_SRC="$ROOT/standalone/smoke/ThreadHistoryArchiveTestMain.java"
APPROVAL_SUMMARY_TEST_SRC="$ROOT/standalone/smoke/ApprovalSummaryTestMain.java"
STDIO_LIFECYCLE_TEST_SRC="$ROOT/standalone/smoke/JsonRpcStdioLifecycleTestMain.java"
MOCK="$ROOT/standalone/mock-app-server.py"
GENERATED="$ROOT/plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/dto/generated/ProtocolDtos.java"

rm -rf "$BUILD"
mkdir -p "$BUILD/classes"

python3 "$ROOT/tools/generate-protocol-dtos.py" \
  --schema "$ROOT/protocol/schema/codex-eclipse-selected.schema.json" \
  --upstream-schema "$ROOT/standalone/schema-fixture" \
  --output "$BUILD/ProtocolDtos.java"
cmp "$GENERATED" "$BUILD/ProtocolDtos.java"

find "$CORE_SRC" -name '*.java' -print > "$BUILD/core-sources.txt"
javac --release 21 -encoding UTF-8 -Xlint:all -Werror -d "$BUILD/classes" @"$BUILD/core-sources.txt" "$SMOKE_SRC" "$RUNTIME_TEST_SRC" "$BUN_RUNTIME_TEST_SRC" "$CONTEXT_MODE_TEST_SRC" "$AGENTS_MD_TEST_SRC" "$DIFF_REVIEW_TEST_SRC" "$RATE_LIMIT_TEST_SRC" "$EXIT_DIAGNOSTICS_TEST_SRC" "$PROJECT_SCOPE_TEST_SRC" "$PROJECT_SCOPE_SECURITY_TEST_SRC" "$WORKSPACE_READ_SECURITY_TEST_SRC" "$WORKSPACE_EDIT_TOOLS_TEST_SRC" "$MINI_JSON_ADVERSARIAL_TEST_SRC" "$JSON_RPC_ADVERSARIAL_TEST_SRC" "$JSON_RPC_OVERLOAD_POLICY_SRC" "$DISK_MAINTENANCE_TEST_SRC" "$FORK_POINTS_TEST_SRC" "$QUEUED_WRITE_TEST_SRC" "$REAL_CLIENT_TEST_SRC" "$STDIO_LIFECYCLE_TEST_SRC" "$THREAD_DETAILS_TEST_SRC" "$HISTORY_ARCHIVE_TEST_SRC" "$APPROVAL_SUMMARY_TEST_SRC" "$ROOT/standalone/smoke/SvnRequestParserTestMain.java" "$ROOT/standalone/smoke/SvnCliInstallerTestMain.java" "$ROOT/standalone/smoke/SvnSystemExecutableTestMain.java"
java -cp "$BUILD/classes" SmokeTestMain "$MOCK"
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.RuntimeInstallerTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.BunRuntimeInstallerTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.ContextModeInstructionsTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.AgentsMdSupportTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.UnifiedDiffReviewTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.RateLimitSupportTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.JsonRpcExitDiagnosticsTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.ProjectScopeTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.ProjectScopeSecurityTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.WorkspaceReadSecurityTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.WorkspaceEditToolsTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.MiniJsonAdversarialTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.JsonRpcAdversarialLimitsTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.JsonRpcOverloadRetryPolicyTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.CodexDiskMaintenanceTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.ThreadForkPointsTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.JsonRpcExpiredQueuedWriteTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.JsonRpcStdioLifecycleTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.CodexRealClientControlPlaneTestMain --mock "$MOCK"

java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.ThreadDetailsTestMain "$ROOT/standalone/history/mock-history-server.py"
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.ThreadHistoryArchiveTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.ApprovalSummaryTestMain

java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.svn.SvnRequestParserTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.svn.SvnCliInstallerTestMain
java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.core.svn.SvnSystemExecutableTestMain
