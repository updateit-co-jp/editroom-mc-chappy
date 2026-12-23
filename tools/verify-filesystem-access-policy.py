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
    scope = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ProjectScope.java")
    constants = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    preferences = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    workspace_scope = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceProjectScope.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    context = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseContextResolver.java")
    security = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/WorkspaceResourceSecurity.java")
    jdt = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/JdtEclipseToolProvider.java")
    fallback = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/WorkspaceProblemsToolProvider.java")
    tests = read("standalone/smoke/ProjectScopeTestMain.java") + read(
        "standalone/smoke/ProjectScopeSecurityTestMain.java")

    require(constants + initializer + preferences + workspace_scope, (
        "ALLOW_OUTSIDE_WORKSPACE_READS",
        "defaults.putBoolean(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS, true)",
        "allowOutsideWorkspaceReads = new Button",
        "allowOutsideWorkspaceReads.getSelection()",
        "allowOutsideWorkspaceReads.setSelection",
        "store.contains(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS)",
    ), "external-read preference")

    require(scope, (
        "boolean allowOutsideWorkspaceReads",
        "allowsRead(Path candidate)",
        "allowsWrite(Path candidate)",
        "allowsAllWrites",
        "':root'='read'",
        '"default_permissions=" + tomlCliString(permissionProfile)',
        "workspaceRoot.toString()",
        "Never create, modify, delete",
        "externalRead=",
    ), "split filesystem scope")
    forbid(scope + service, (
        "FALLBACK_PERMISSION_PROFILE",
        "compatibility permissions",
        "retrying with compatibility permissions",
    ), "broad write fallback")
    require(service, (
        "standalone App Server executable cannot receive the filesystem permission profile",
        "launchScope.permissionConfigOverrides()",
        "selected-project write sandbox active",
    ), "fail-closed App Server startup")

    require(view + context, (
        "allowsRead",
        "allowsWrite",
        "allowsAllWrites",
        "__codexAllowOutsideWorkspaceReads",
        "__codexPathWritable",
        '"read".equals(access)',
    ), "UI read/write routing")
    require(security + jdt + fallback, (
        "requireReadableOpenProject",
        "requireWritableInsideOpenProject",
        "isReadableInProject",
        "Read access outside the Eclipse workspace is disabled",
        "requireSelectedProjectWrite",
        "__codexPathWritable",
    ), "Eclipse tool read/write boundary")

    require(tests, (
        "generated permission profiles must select a default profile for App Server startup",
        "default permission selection must follow the selected profile name",
        "external reads must be allowed when enabled",
        "external writes must be rejected",
        "workspace-only policy must reject external reads",
        "symlink write escape must be rejected",
    ), "filesystem policy regression")

    print("FILESYSTEM ACCESS POLICY VALIDATION PASSED")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
