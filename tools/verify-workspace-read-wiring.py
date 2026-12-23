#!/usr/bin/env python3
"""Check that shell-free workspace tools and safe reads are wired in all paths."""
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def source(name: str) -> str:
    return (ROOT / name).read_text(encoding="utf-8")


def require(text: str, markers: tuple[str, ...], label: str) -> None:
    for marker in markers:
        if marker not in text:
            raise AssertionError(f"{label}: missing {marker!r}")


core = source("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/WorkspaceReadTools.java")
approvals = source("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/WorkspaceReadCommandApprovals.java")
scope = source("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ProjectScope.java")
workspace = source("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceProjectScope.java")
view = source("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
coordinator = source("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexTurnCoordinator.java")

require(core, (
    'NAMESPACE = "eclipse_workspace"', 'function("list_files"',
    'function("search_text"', 'function("read_file"',
    "Files.walkFileTree(root", "scope.allowsWorkspaceRead(path)",
    '"item/tool/call"', '"contentItems"',
), "native tools")
require(approvals, (
    '"item/commandExecution/requestApproval"', '"decision", "accept"',
    "!Files.isDirectory(cwd)", "safeDiscovery(inner)",
    "scope.allowsWorkspaceRead(requested)", 'params.get("additionalPermissions")',
    'SAFE_FILE_LIST', 'WINDOWS_POWERSHELL',
), "narrow one-shot approval")
require(scope, (
    "allowsWorkspaceRead(Path candidate)", "readableProjects", "permissionConfigOverrides()",
    '"=\'read\'"', '"=\'write\'"', '"|read:"',
    'eclipse_workspace tools',
), "immutable project scope")
require(workspace, (
    "new ProjectScope(workspaceRoot, available, false, allowOutsideWorkspaceReads, available)",
    "new ProjectScope(workspaceRoot, projects, true, allowOutsideWorkspaceReads, available)",
), "all-open-project read boundary")
require(view, (
    "workspaceAndEclipseTools(settings, availableTools)",
    "workspaceAndEclipseTools(store, available)",
    "WorkspaceReadTools.definitions()", "WorkspaceReadTools.handles(request)",
    "scope, tool, arguments, FileChangeSupport::workspaceCharset, FileChangeSupport::explicitWorkspaceCharset)",
    "WorkspaceEditTools.definitions()", "WorkspaceEditTools.handles(request)",
    "WorkspaceReadCommandApprovals.automaticResponse(",
    '"workspace-read-v1|svn-tools-v2|"',
    '"item/fileChange/requestApproval".equals(request.method())',
    '"item/commandExecution/requestApproval".equals(request.method())',
), "view registration and approval routing")
require(coordinator, (
    "WorkspaceReadTools.handles(request)",
    "WorkspaceReadTools.execute(",
    "WorkspaceEditTools.execute(",
    "run.submission.scope(), tool, args, FileChangeSupport::workspaceCharset, FileChangeSupport::explicitWorkspaceCharset)",
    "WorkspaceReadCommandApprovals.automaticResponse(",
    "awaitUserDecision(run, request)",
), "background run routing")

# Explicitly keep the preference-dependent optional JDT namespace unchanged.
registry = source("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseToolRegistry.java")
require(registry, ("ECLIPSE_TOOLS_ENABLED", 'NAMESPACE = EclipseDynamicTools.NAMESPACE'),
        "opt-in JDT tool behavior")

print("WORKSPACE READ REGISTRATION / APPROVAL WIRING VALIDATION PASSED")
