#!/usr/bin/env python3
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def read(relative: str) -> str:
    return (ROOT / relative).read_text(encoding="utf-8")


def require(source: str, markers: tuple[str, ...], label: str) -> None:
    missing = [marker for marker in markers if marker not in source]
    if missing:
        raise AssertionError(f"{label} is missing: {', '.join(missing)}")


def forbid(source: str, markers: tuple[str, ...], label: str) -> None:
    present = [marker for marker in markers if marker in source]
    if present:
        raise AssertionError(f"{label} contains forbidden patterns: {', '.join(present)}")


def main() -> int:
    rpc = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/JsonRpcConnection.java")
    mini_json = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/MiniJson.java")
    scope = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ProjectScope.java")
    path_security = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/PathSecurity.java")
    dispatcher = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/NotificationDispatcher.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    context = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseContextResolver.java")
    file_changes = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/FileChangeSupport.java")
    command_dialog = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CommandApprovalDialog.java")
    jdt = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/JdtEclipseToolProvider.java")
    fallback = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/WorkspaceProblemsToolProvider.java")
    bounded_tools = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/BoundedToolExecutor.java")
    workspace_security = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/WorkspaceResourceSecurity.java")
    tool_arguments = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/ToolArguments.java")

    require(rpc, (
        "MAX_STDOUT_LINE_CHARS = 64 * 1024 * 1024",
        "MAX_OVERSIZE_DRAIN_CHARS = 128 * 1024 * 1024",
        "MAX_PENDING_REQUESTS = 256",
        "MAX_WRITER_QUEUE_SIZE = 16",
        "MAX_OUTBOUND_MESSAGE_CHARS = 2 * 1024 * 1024",
        "MAX_WRITER_RETAINED_CHARS = 8 * 1024 * 1024",
        "writerRetainedChars.tryAcquire",
        "estimateRetainedChars",
        "pendingWrites",
        "pendingRetryWaits",
        "!method.equals(method.strip())",
        "JSON-RPC connection stopped before queued write completed",
        "new ArrayBlockingQueue",
        "pendingSlots.tryAcquire()",
        "readLimitedLine",
        "drainLine",
        "request.fail",
    ), "JSON-RPC transport bounds")
    forbid(rpc, ("Executors.newSingleThreadExecutor(new JsonRpc",), "JSON-RPC transport")

    require(mini_json, (
        "MAX_NESTING_DEPTH = 128",
        "MAX_COLLECTION_ENTRIES = 50_000",
        "MAX_TOTAL_VALUES = 200_000",
        "MAX_STRING_CHARS = 64 * 1024 * 1024",
        "IdentityHashMap",
        "Cyclic JSON container",
    ), "JSON parser/writer limits")
    require(scope + path_security, (
        "PathSecurity.isWithin",
        "toRealPath",
        "allowsRead",
        "allowsWrite",
        "':root'='read'",
        "Never create, modify, delete",
    ), "canonical split read/write project scope")
    forbid(scope + service, (
        "FALLBACK_PERMISSION_PROFILE",
        "compatibility permissions",
    ), "filesystem permission fallback")

    require(dispatcher, (
        "MAX_QUEUE_SIZE",
        "MAX_PAYLOAD_DEPTH",
        "MAX_PAYLOAD_STRING_CHARS",
        "MAX_COLLECTION_ENTRIES",
        "boundedParams",
    ), "notification payload bounds")
    require(service, (
        "MAX_PENDING_SERVER_REQUESTS = 8",
        "pendingServerRequestSlots.tryAcquire()",
        "pendingServerRequestSlots.release()",
        "MAX_RUNTIME_TASK_QUEUE = 2",
        "new ArrayBlockingQueue<>(MAX_RUNTIME_TASK_QUEUE)",
        "new ThreadPoolExecutor.AbortPolicy()",
        "cancelRuntimeOperations",
    ), "in-flight server request and runtime task bounds")
    forbid(service, (
        "Executors.newSingleThreadExecutor",
        "Executors.newCachedThreadPool",
    ), "Codex UI runtime executor")
    require(view, (
        "MAX_PROMPT_CHARS = 200_000",
        "MAX_ATTACHMENTS = 8",
        "MAX_ATTACHMENT_TOTAL_CHARS = 800_000",
        "MAX_MESSAGE_CHARS = 1_000_000",
        "MAX_TRACKED_AGENT_MESSAGES = 128",
        "MAX_CONTEXT_MODE_ITEMS = 128",
        "MAX_ADDITIONAL_PERMISSION_PATHS = 64",
        "putBounded(agentMessagePhases",
        "addBounded(contextModeMcpItems",
        '"item/fileChange/requestApproval".equals(request.method())',
        '"item/commandExecution/requestApproval".equals(request.method())',
        "commandCwdWithinScope",
        'Map.of("decision", "decline")',
    ), "UI request and approval hardening")
    forbid(view, (
        'request.method().contains("fileChange")',
        'request.method().contains("commandExecution")',
        'MessageDialog.openQuestion(getSite().getShell(), "Codex approval"',
    ), "server request dispatch")

    require(context, (
        "MAX_ATTACHMENT_CONTENT_CHARS",
        "MAX_PROBLEM_TREE_ELEMENTS",
        "MAX_PROBLEM_CONTENT_CHARS",
        "boundedProblemText",
    ), "context attachment bounds")
    require(file_changes, (
        "MAX_CHANGES_PER_ITEM",
        "MAX_ACTIVE_ITEMS",
        "MAX_TRACKED_THREADS",
        "reviewsByThread",
        "MAX_ORIGINALS_PER_ITEM",
        "MAX_DIFF_CHARS",
        "MAX_COMPARE_BYTES",
    ), "file-change retention bounds")
    require(command_dialog, (
        "MAX_FIELD_CHARS",
        "MAX_DETAILS_CHARS",
        "MAX_VALUE_DEPTH",
        "MAX_VALUE_ENTRIES",
        "boundedValue",
        "IdentityHashMap",
    ), "command approval payload bounds")
    forbid(command_dialog, (
        "private final Map<String, Object> params",
        "String.valueOf(params)",
        "String.valueOf(actions)",
    ), "command approval retained payload")

    combined_tools = jdt + fallback
    forbid(combined_tools, ("Executors.newSingleThreadExecutor", "CompletableFuture.supplyAsync"),
           "Eclipse tool providers")
    require(combined_tools, (
        "BoundedToolExecutor",
        "CleanBuildGuard",
        "ToolArguments.copy",
        "WorkspaceResourceSecurity.requireWritableInsideOpenProject",
        "WorkspaceResourceSecurity.requireReadableOpenProject",
        "WorkspaceResourceSecurity.isReadableInProject",
        "MAX_TOOL_OUTPUT_CHARS",
        "MAX_MARKER_MESSAGE_CHARS",
    ), "Eclipse tool hardening")
    require(bounded_tools, (
        "MAX_QUEUED_TASKS = 16",
        "ArrayBlockingQueue",
        "shutdownNow",
        "queued.reject",
    ), "bounded Eclipse tool executor")
    require(workspace_security, (
        "PathSecurity.isWithin",
        "getLocationURI",
        "Refusing linked or symbolic resource",
    ), "physical workspace containment")
    require(tool_arguments, (
        "MAX_ARGUMENTS = 32",
        "MAX_STRING_CHARS = 4_096",
        "Unsupported Eclipse tool argument type",
    ), "dynamic tool argument limits")

    print("ADVERSARIAL HARDENING VALIDATION PASSED")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except AssertionError as error:
        print(f"ADVERSARIAL HARDENING VALIDATION FAILED: {error}")
        raise SystemExit(1)
