#!/usr/bin/env python3
from __future__ import annotations

import hashlib
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
PRODUCT_VERSION = "1.0.0"
VERSION = f"{PRODUCT_VERSION}-SNAPSHOT"
BUNDLE_VERSION = f"{PRODUCT_VERSION}.qualifier"
MAVEN_VERSION = "3.9.11"
TYCHO_VERSION = "5.0.3"


def fail(message: str) -> None:
    raise AssertionError(message)


def read(relative: str) -> str:
    path = ROOT / relative
    if not path.is_file():
        fail(f"missing required source file: {relative}")
    return path.read_text(encoding="utf-8")


def pom(relative: str) -> ET.Element:
    return ET.parse(ROOT / relative).getroot()


def text(node: ET.Element | None) -> str:
    return "" if node is None or node.text is None else node.text.strip()


def verify_parent_pom() -> None:
    root = pom("pom.xml")
    if text(root.find("m:version", NS)) != VERSION:
        fail(f"root pom version must be {VERSION}")
    properties = root.find("m:properties", NS)
    if properties is None:
        fail("root pom properties are missing")
    values = {child.tag.rsplit("}", 1)[-1]: text(child) for child in properties}
    if values.get("tycho.version") != TYCHO_VERSION:
        fail(f"tycho.version must be {TYCHO_VERSION}")
    if values.get("maven.minimum.version") != MAVEN_VERSION:
        fail(f"maven.minimum.version must be {MAVEN_VERSION}")

    plugins = root.findall("./m:build/m:plugins/m:plugin", NS)
    by_id = {text(p.find("m:artifactId", NS)): p for p in plugins}
    extension = by_id.get("tycho-maven-plugin")
    if extension is None or text(extension.find("m:extensions", NS)) != "true":
        fail("tycho-maven-plugin must be configured as a build extension")
    target = by_id.get("target-platform-configuration")
    if target is None:
        fail("target-platform-configuration is missing")
    target_file = text(target.find("./m:configuration/m:target/m:file", NS))
    expected = (
        "${maven.multiModuleProjectDirectory}/releng/"
        "jp.updateit.editroom.mcchappy.target/jp.updateit.editroom.mcchappy.target.target"
    )
    if target_file != expected:
        fail(f"target file path must be reactor-root based: {target_file!r}")


def verify_child_poms() -> None:
    modules = [
        "releng/jp.updateit.editroom.mcchappy.target/pom.xml",
        "plugins/jp.updateit.editroom.mcchappy.core/pom.xml",
        "plugins/jp.updateit.editroom.mcchappy.ui/pom.xml",
        "plugins/jp.updateit.editroom.mcchappy.tools.eclipse/pom.xml",
        "features/jp.updateit.editroom.mcchappy.feature/pom.xml",
        "releng/jp.updateit.editroom.mcchappy.repository/pom.xml",
    ]
    for relative in modules:
        root = pom(relative)
        parent_version = text(root.find("./m:parent/m:version", NS))
        if parent_version != VERSION:
            fail(f"{relative} parent version is {parent_version!r}, expected {VERSION}")

    repository = pom("releng/jp.updateit.editroom.mcchappy.repository/pom.xml")
    plugins = repository.findall("./m:build/m:plugins/m:plugin", NS)
    repo_plugin = next(
        (p for p in plugins if text(p.find("m:artifactId", NS)) == "tycho-p2-repository-plugin"),
        None,
    )
    if repo_plugin is None:
        fail("repository pom must configure tycho-p2-repository-plugin")
    goals = {text(g) for g in repo_plugin.findall("./m:executions/m:execution/m:goals/m:goal", NS)}
    if "archive-repository" not in goals:
        fail("repository pom must execute archive-repository")
    if text(repo_plugin.find("./m:configuration/m:includeAllDependencies", NS)) != "false":
        fail("install repository must remain thin and must not aggregate Eclipse platform dependencies")
    if text(repo_plugin.find("./m:configuration/m:filterProvided", NS)) != "true":
        fail("thin repository must filter dependencies supplied by the host Eclipse installation")
    if text(repo_plugin.find("./m:configuration/m:addIUTargetRepositoryReferences", NS)) != "false":
        fail("offline repository must not reference target-platform repositories")
    if text(repo_plugin.find("./m:configuration/m:addPomRepositoryReferences", NS)) != "false":
        fail("offline repository must not reference POM repositories")
    if text(repo_plugin.find("./m:configuration/m:finalName", NS)) != "${codex.p2.archive.name}":
        fail("repository archive finalName must use codex.p2.archive.name")
    properties = repository.find("m:properties", NS)
    if properties is None:
        fail("repository pom properties are missing")
    values = {child.tag.rsplit("}", 1)[-1]: text(child) for child in properties}
    if values.get("codex.release.version") != PRODUCT_VERSION:
        fail(f"codex.release.version must default to {PRODUCT_VERSION}")
    if values.get("codex.p2.archive.name") != "editroom-mc-chappy-update-site-${codex.release.version}":
        fail("thin p2 archive name is incorrect")
    if values.get("codex.dropins.archive.name") != "editroom-mc-chappy-dropins-${codex.release.version}":
        fail("dropins archive name is incorrect")
    if values.get("codex.zero.network.archive.name") != "editroom-mc-chappy-zero-network-installer-${codex.release.version}":
        fail("zero-network installer archive name is incorrect")

    antrun = next(
        (p for p in plugins if text(p.find("m:artifactId", NS)) == "maven-antrun-plugin"),
        None,
    )
    if antrun is None:
        fail("repository pom must publish the installable archive to dist")
    antrun_xml = ET.tostring(antrun, encoding="unicode")
    for marker in (
        "${validation.dir}/content.jar",
        "${validation.dir}/artifacts.jar",
        "${validation.dir}/features",
        "${validation.dir}/plugins",
        "${codex.dist.dir}/${codex.p2.archive.name}.zip",
        "${codex.dist.dir}/${codex.dropins.archive.name}.zip",
        "${codex.dist.dir}/${codex.zero.network.archive.name}.zip",
        "${zero.network.root}/payload/mc-chappy",
        "${maven.multiModuleProjectDirectory}/installer",
        "jp.updateit.editroom.mcchappy.core_*.jar",
        "jp.updateit.editroom.mcchappy.ui_*.jar",
        "jp.updateit.editroom.mcchappy.tools.eclipse_*.jar",
        "foreign.bundle.count",
    ):
        if marker not in antrun_xml:
            fail(f"install artifact validation is missing {marker}")



def verify_target_definition() -> None:
    target_path = ROOT / "releng/jp.updateit.editroom.mcchappy.target/jp.updateit.editroom.mcchappy.target.target"
    target = ET.parse(target_path).getroot()
    units = {unit.attrib.get("id", "") for unit in target.findall("./locations/location/unit")}
    if "org.eclipse.platform.feature.group" not in units:
        fail("target definition must include org.eclipse.platform.feature.group")
    for required in ("org.eclipse.jdt.core", "org.eclipse.jdt.core.manipulation"):
        if required not in units:
            fail(f"target definition must include {required} for Eclipse IDE tools")
    if "org.eclipse.platform.sdk" in units:
        fail("org.eclipse.platform.sdk is not an IU in the Eclipse 2025-06 repository")
    if "org.eclipse.equinox.executable.feature.group" in units:
        fail("executable feature is unnecessary for plugin/feature/repository build")
    repositories = {
        repository.attrib.get("location", "")
        for repository in target.findall("./locations/location/repository")
    }
    if "https://download.eclipse.org/releases/2025-06" not in repositories:
        fail("target definition must use the Eclipse 2025-06 release repository")

def verify_feature_installability() -> None:
    feature = ET.parse(ROOT / "features/jp.updateit.editroom.mcchappy.feature/feature.xml").getroot()
    feature_imports = feature.findall("./requires/import")
    if feature_imports:
        imported = [item.attrib for item in feature_imports]
        fail(
            "feature-level imports make installation into minimal RCP products brittle; "
            f"use bundle requirements instead: {imported}"
        )


def verify_versions() -> None:
    expected = {
        "plugins/jp.updateit.editroom.mcchappy.core/META-INF/MANIFEST.MF": f"Bundle-Version: {BUNDLE_VERSION}",
        "plugins/jp.updateit.editroom.mcchappy.ui/META-INF/MANIFEST.MF": f"Bundle-Version: {BUNDLE_VERSION}",
        "plugins/jp.updateit.editroom.mcchappy.tools.eclipse/META-INF/MANIFEST.MF": f"Bundle-Version: {BUNDLE_VERSION}",
        "plugins/jp.updateit.editroom.mcchappy.fonts/META-INF/MANIFEST.MF": f"Bundle-Version: {BUNDLE_VERSION}",
        "features/jp.updateit.editroom.mcchappy.fonts.feature/feature.xml": f'version="{BUNDLE_VERSION}"',
        "features/jp.updateit.editroom.mcchappy.feature/feature.xml": f'version="{BUNDLE_VERSION}"',
        "releng/jp.updateit.editroom.mcchappy.repository/category.xml": '<feature id="jp.updateit.editroom.mcchappy.feature">',
    }
    for relative, marker in expected.items():
        if marker not in read(relative):
            fail(f"{relative} does not contain {marker!r}")



def verify_pde_build_properties() -> None:
    core = read("plugins/jp.updateit.editroom.mcchappy.core/build.properties")
    ui = read("plugins/jp.updateit.editroom.mcchappy.ui/build.properties")
    tools = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/build.properties")
    expected_core = "bin.includes = META-INF/,\\\n               ."
    expected_ui = "bin.includes = META-INF/,\\\n               .,\\\n               plugin.xml,\\\n               webview/"
    if expected_core not in core:
        fail("core build.properties must use PDE line continuations and include the bundle root")
    if expected_ui not in ui or "fonts/" in ui:
        fail("UI build.properties must include plugin.xml and webview/, but not the optional fonts/")
    hashes = {
        "transcript-regular.woff2": "8209e0128a21291187b3b7dc471025687190c40a62b6e3961497c3ed0431b001",
        "transcript-bold.woff2": "195c0687b2939dcfea5209bde879f5e12a1e1336d476bf414448fcd31a2e73c1",
    }
    for face, digest in hashes.items():
        font = ROOT / "plugins/jp.updateit.editroom.mcchappy.fonts/fonts" / face
        if not font.is_file() or hashlib.sha256(font.read_bytes()).hexdigest() != digest:
            fail(f"missing or unexpected WebView font: {face}")
    notices = read("plugins/jp.updateit.editroom.mcchappy.fonts/fonts/NOTICES.txt")
    for marker in ("SIL OPEN FONT LICENSE Version 1.1", "UDEV Gothic", "Nerd Fonts", "Codicons",
                   "Powerline Symbols", "Font Awesome", "Font Logos", "Pictogrammers"):
        if marker not in notices:
            fail(f"missing WebView font notice: {marker}")
    for asset in ("transcript.html", "transcript.js", "transcript.css"):
        if not read(f"plugins/jp.updateit.editroom.mcchappy.ui/webview/{asset}").strip():
            fail(f"empty WebView resource: {asset}")
    if expected_core not in tools:
        fail("tools build.properties must include the bundle root")
    plugin_xml = read("plugins/jp.updateit.editroom.mcchappy.ui/plugin.xml")
    for marker in (
        'point="org.eclipse.ui.views"',
        'point="org.eclipse.ui.preferencePages"',
        'point="org.eclipse.core.runtime.preferences"',
        'class="jp.updateit.editroom.mcchappy.ui.CodexView"',
        'class="jp.updateit.editroom.mcchappy.ui.CodexPreferencePage"',
    ):
        if marker not in plugin_xml:
            fail(f"plugin.xml is missing required extension declaration: {marker}")


def verify_manifest_dependencies() -> None:
    manifest = read("plugins/jp.updateit.editroom.mcchappy.ui/META-INF/MANIFEST.MF")
    resolver = read(
        "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseContextResolver.java"
    )
    if " org.eclipse.jface," not in manifest:
        fail("UI bundle must directly require org.eclipse.jface for JFaceResources")
    if " org.eclipse.jface.text," not in manifest:
        fail(
            "UI bundle must directly require org.eclipse.jface.text when using "
            "org.eclipse.jface.text.ITextSelection"
        )
    for forbidden in (
        " org.eclipse.text,",
        " org.eclipse.jdt.core,",
        " org.eclipse.jdt.core.manipulation,",
    ):
        if forbidden in manifest:
            fail(f"base UI bundle must not require optional Eclipse/JDT tooling: {forbidden.strip()}")
    tools_manifest = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/META-INF/MANIFEST.MF")
    for required in (
        "org.eclipse.jdt.core;resolution:=optional",
        "org.eclipse.jdt.core.manipulation;resolution:=optional",
    ):
        if required not in tools_manifest:
            fail(f"optional tools bundle is missing optional dependency: {required}")
    if "import org.eclipse.jface.text.ITextSelection;" not in resolver:
        fail("selection integration no longer imports ITextSelection as expected")

def verify_runtime_management() -> None:
    resolver = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexExecutableResolver.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    constants = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java")
    installer = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexReleaseInstaller.java")
    bun_installer = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/BunReleaseInstaller.java")
    feature = read("features/jp.updateit.editroom.mcchappy.feature/feature.xml")
    root_pom = read("pom.xml")
    for forbidden in (
        "jp.updateit.editroom.mcchappy.runtime.macosx.aarch64",
        "jp.updateit.editroom.mcchappy.runtime.macosx.x86_64",
    ):
        if forbidden in feature or forbidden in root_pom:
            fail(f"build-time bundled runtime must not remain in feature/reactor: {forbidden}")
    for marker in (
        "RUNTIME_MODE_EXISTING",
        "RUNTIME_MODE_MANAGED",
        "MANAGED_VERSION",
    ):
        if marker not in constants:
            fail(f"runtime preference constants are missing {marker}")
    for marker in (
        "resolveManaged",
        "managedInstaller",
        'Path.of("/opt/homebrew/bin/codex")',
    ):
        if marker not in resolver:
            fail(f"Codex executable resolver is missing {marker}")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    for marker in (
        "preference.detectAndUse",
        "preference.downloadUpdate",
        "preference.removeVersion",
        "preference.testManaged",
    ):
        if marker not in preference or marker + "=" not in messages:
            fail(f"Codex preference UI is missing localized control {marker}")
    for marker in (
        'DEFAULT_VERSION = "latest"',
        "api.github.com",
        "repos/openai/codex/releases",
        "sha256:",
        "codex-aarch64-apple-darwin.tar.gz",
        "pc-windows-msvc.exe",
        'stem + ".zip"',
        'stem + ".tar.gz"',
        "selectPublishedAsset",
        '"binary".equals(platform.archiveType())',
    ):
        if marker not in installer:
            fail(f"managed Codex downloader is missing {marker}")
    if read("protocol/codex-version.lock").strip() != "0.163.0":
        fail("protocol/codex-version.lock must record the 0.163.0 protocol baseline")

    for marker in (
        "repos/oven-sh/bun/releases",
        "github.com/oven-sh/bun/releases/download/",
        "sha256:",
        "bun-linux-x64-baseline.zip",
        "bun-windows-x64-baseline.zip",
        "bun-darwin-aarch64.zip",
        "validateExecutable",
        "findActiveInstalled",
    ):
        if marker not in bun_installer:
            fail(f"managed Bun downloader is missing {marker}")

    if "defaults.put(PreferenceConstants.RUNTIME_MODE, PreferenceConstants.RUNTIME_MODE_MANAGED)" not in initializer:
        fail("fresh installations must default to plugin-managed Codex CLI")
    for marker in (
        "prepareManagedRuntime",
        "is not installed; downloading it now",
        "runtimePreparing",
        "installManaged(version",
        "prepareContextMode",
        "installManagedBun",
        "downloading a private Bun runtime now",
    ):
        if marker not in service:
            fail(f"automatic managed runtime provisioning is missing {marker}")
    for marker in (
        "cause == null",
        "Codex UI service is not initialized",
        "Connect returned no result",
    ):
        if marker not in view:
            fail(f"Connect/NPE hardening is missing {marker}")


def verify_nullable_protocol_payloads() -> None:
    json_values = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/JsonValues.java")
    generator = read("tools/generate-protocol-dtos.py")
    generated = read(
        "plugins/jp.updateit.editroom.mcchappy.core/src/"
        "jp/updateit/editroom/mcchappy/core/dto/generated/ProtocolDtos.java"
    )
    mock = read("standalone/mock-app-server.py")
    for required in (
        "immutableObject",
        "Collections.unmodifiableMap(new LinkedHashMap<>(source))",
        "immutableArray",
    ):
        if required not in json_values:
            fail(f"null-tolerant JSON collection handling is missing {required}")
    if "Map.copyOf(map)" in generator or "Map.copyOf(map)" in generated:
        fail("generated protocol DTOs must not use Map.copyOf on nullable JSON payloads")
    if "JsonValues.immutableObject(map)" not in generator:
        fail("DTO generator must emit null-tolerant raw map copies")
    if "JsonValues.immutableObject(map)" not in generated:
        fail("checked-in DTOs are stale; regenerate ProtocolDtos.java")
    for nullable_fixture in ('"gitInfo": None', '"upgrade": None', 'None, "medium"'):
        if nullable_fixture not in mock:
            fail(f"nullable protocol regression fixture is missing {nullable_fixture}")




def verify_history_and_ui_threading() -> None:
    client = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexAppServerClient.java")
    page = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ThreadHistoryPage.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    mock = read("standalone/mock-app-server.py")

    for marker in (
        'params.put("useStateDbOnly", false)',
        'Math.min(limit, 25)',
        'connection.request("thread/list", threadListParams(cwd, cursor, limit), historyTimeout)',
        'Duration.ofMinutes(3)',
    ):
        if marker not in client:
            fail(f"thread history RPC optimization is missing {marker}")
    for marker in (
        'record ThreadHistoryPage',
        'String reasoningEffort) {',
        'compactTitle',
        'TITLE_LIMIT = 160',
    ):
        if marker not in page:
            fail(f"lightweight thread history projection is missing {marker}")
    for marker in (
        'HISTORY_PAGE_SIZE = 20',
        'service.threadHistory(filterCwd, cursor, HISTORY_PAGE_SIZE, archived)',
        'historyLoadMoreButton',
        'historyRecentOnly',
        'ExecutionSettingsPolicy.Selection executionSelection =',
        'ExecutionSettingsPolicy.requested(selectedModel(), selectedEffort())',
        'turns.submit(new CodexTurnCoordinator.Submission(',
        'turns.start(run)',
        'service.readThreadWindow(requestedThreadId)',
    ):
        if marker not in view:
            fail(f"history/UI threading implementation is missing {marker}")
    for forbidden in (
        'service.threadList(null, null, 100)',
        'service.startTurn(id, message, cwd, selectedModel(), selectedEffort())',
        'service.startThread(cwd, selectedModel())',
        'service.resumeThread(entry.id(), selectedModel()',
        'configured.isEmpty() && desiredSignature.equals(threadToolSignature)',
    ):
        if forbidden in view:
            fail(f"UI thread regression remains in CodexView: {forbidden}")
    for marker in (
        'PreferenceConstants.REQUEST_TIMEOUT_SECONDS, 60',
        'PreferenceConstants.HISTORY_TIMEOUT_SECONDS, 180',
        'Duration.ofSeconds(controlSeconds)',
        'Duration.ofSeconds(historySeconds)',
    ):
        if marker not in initializer + service:
            fail(f"timeout configuration is missing {marker}")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    for marker in (
        'preference.rpcTimeout=',
        'preference.historyTimeout=',
        'They do not limit a running Codex turn',
    ):
        if marker not in messages:
            fail(f"timeout preference guidance is missing {marker}")
    for marker in (
        'params.get("useStateDbOnly") is not False',
        'range(2, 43)',
        'history_index == 42',
        '"x" * 20000',
    ):
        if marker not in mock:
            fail(f"history performance regression fixture is missing {marker}")

def verify_plan_mode_and_conversation_ui() -> None:
    client = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexAppServerClient.java")
    formatter = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ThreadTranscriptFormatter.java")
    constants = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    renderer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ChatTranscriptRenderer.java")
    mock = read("standalone/mock-app-server.py")

    for marker in (
        '"experimentalApi", true',
        '"optOutNotificationMethods", DEFAULT_OPT_OUT_NOTIFICATION_METHODS',
        '"collaborationMode"',
        '"plan".equals(normalizedMode)',
        '"mode", normalizedMode',
        '"reasoning_effort"',
        'settings.put("developer_instructions",',
    ):
        if marker not in client:
            fail(f"plan-mode protocol integration is missing {marker}")
    for marker in (
        'DEFAULT_MODEL',
        'DEFAULT_EFFORT',
        'CHAT_FONT',
    ):
        if marker not in constants or marker not in initializer:
            fail(f"conversation preference is missing {marker}")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    for marker in (
        'preference.defaultModel',
        'preference.defaultEffort',
        'preference.conversationFont',
    ):
        if marker not in preference or marker + '=' not in messages:
            fail(f"conversation preference UI is missing localized control {marker}")
    if 'FontDialog' not in preference:
        fail("conversation preference UI is missing FontDialog")
    for marker in (
        'modeCombo.setItems(modeItems())',
        'installModeToolTip()',
        'modeToolTip.setVisible(true)',
        'String mode = compact ? "compact" : agentMode.appServerMode();',
        'turns.start(run)',
        'chatRenderer.appendUser(run.submission().displayText())',
        'List<TurnTranscript> transcript = ThreadTranscriptFormatter.turns(snapshot);',
        'compactTurnsForUi(transcript)',
        'latestPlanFromTurns(transcript)',
    ):
        if marker not in view:
            fail(f"plan/chat View integration is missing {marker}")
    for marker in (
        'setLineAlignment',
        'user && heading ? SWT.RIGHT : SWT.LEFT',
        'ConversationMarkdown.render',
        'code.borderStyle = SWT.BORDER_SOLID',
        'JFaceResources.getTextFont()',
    ):
        if marker not in renderer:
            fail(f"friendly conversation rendering is missing {marker}")
    for marker in ('enum Role', 'record Message', 'case "plan"'):
        if marker not in formatter:
            fail(f"structured transcript projection is missing {marker}")
    for marker in (
        'experimentalApi") is not True',
        'params.get("collaborationMode")',
        'mode not in ("plan", "default")',
        'developer_instructions',
        '"developer_instructions" not in settings or developer_instructions is not None',
    ):
        if marker not in mock:
            fail(f"plan-mode regression fixture is missing {marker}")



def verify_preferences_layout_and_eclipse_tools() -> None:
    constants = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    registry = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseToolRegistry.java")
    support = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseToolSupport.java")
    executor = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/JdtEclipseToolProvider.java")
    fallback_executor = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/WorkspaceProblemsToolProvider.java")
    tools_activator = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/ToolsPlugin.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    client = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexAppServerClient.java")
    manifest = read("plugins/jp.updateit.editroom.mcchappy.ui/META-INF/MANIFEST.MF")
    mock = read("standalone/mock-app-server.py")
    smoke = read("standalone/smoke/SmokeTestMain.java")

    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    for marker in (
        'preference.connectionGroup',
        'preference.connectRefresh',
        'preference.signInChatGpt',
    ):
        if marker not in preference or marker + '=' not in messages:
            fail(f"Preferences connection/tool UI is missing localized control {marker}")
    for marker in ('defaultModel = new Combo', 'createEclipseToolsGroup(root)'):
        if marker not in preference:
            fail(f"Preferences connection/tool UI is missing {marker}")
    for marker in (
        'UiMessages.bindText(newThreadButton, "view.newThread")',
        'status = new Label(normalInputSection, SWT.NONE)',
        'sendButton = new Button(sendRow, SWT.PUSH)',
        'EclipseToolRegistry.definitions',
        'support.availableTools()',
        '"item/tool/call"',
    ):
        if marker not in view:
            fail(f"compact View/dynamic tool integration is missing {marker}")
    for forbidden in (
        'status = new Label(toolbar',
    ):
        if forbidden in view:
            fail(f"obsolete wide toolbar element remains: {forbidden}")
    for marker in (
        'ECLIPSE_TOOLS_ENABLED',
        'TOOL_DEPENDENCIES',
        'TOOL_FORMAT',
        'TOOL_ORGANIZE_IMPORTS',
        'TOOL_PROBLEMS',
        'TOOL_CLEAN_PROJECT_BUILD',
    ):
        if marker not in constants or marker not in initializer:
            fail(f"Eclipse tool preference is missing {marker}")
    for marker in (
        'defaults.putBoolean(PreferenceConstants.ECLIPSE_TOOLS_ENABLED, false)',
        'defaults.putBoolean(PreferenceConstants.TOOL_DEPENDENCIES, false)',
        'defaults.putBoolean(PreferenceConstants.TOOL_FORMAT, false)',
        'defaults.putBoolean(PreferenceConstants.TOOL_ORGANIZE_IMPORTS, false)',
        'defaults.putBoolean(PreferenceConstants.TOOL_PROBLEMS, false)',
        'defaults.putBoolean(PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD, false)',
    ):
        if marker not in initializer:
            fail(f"Eclipse tool must default OFF: {marker}")
    for marker in (
        '"type", "namespace"',
        '"inputSchema"',
        'INSPECT_DEPENDENCIES',
        'FORMAT_JAVA_FILE',
        'ORGANIZE_IMPORTS',
        'GET_PROBLEMS',
        'CLEAN_PROJECT_BUILD',
        'open Eclipse project root',
    ):
        if marker not in registry:
            fail(f"dynamic Eclipse tool definition is missing {marker}")
    for marker in (
        'OrganizeImportsOperation',
        'ToolFactory.createCodeFormatter',
        'IMarker.PROBLEM',
        'SearchEngine().search',
        'ensureEditorNotDirty',
        'IncrementalProjectBuilder.CLEAN_BUILD',
        'IncrementalProjectBuilder.FULL_BUILD',
        'project.refreshLocal(IResource.DEPTH_INFINITE',
        'Problems scope must resolve to an open Eclipse project',
        'WorkspaceResourceSecurity.isReadableInProject',
    ):
        if marker not in executor:
            fail(f"Eclipse tool implementation is missing {marker}")
    if 'org.eclipse.jdt.core' in manifest:
        fail("base UI manifest must not require JDT")
    for marker in (
        'DynamicToolProvider',
        'getServiceReference',
        'availableTools()',
    ):
        if marker not in support:
            fail(f"optional tool service integration is missing {marker}")
    for marker in (
        'registerService(DynamicToolProvider.class',
        'new JdtEclipseToolProvider()',
        'WorkspaceProblemsToolProvider',
    ):
        if marker not in tools_activator:
            fail(f"optional tool bundle activation is missing {marker}")
    for marker in (
        'EclipseDynamicTools.CLEAN_PROJECT_BUILD',
        'IncrementalProjectBuilder.CLEAN_BUILD',
        'IncrementalProjectBuilder.FULL_BUILD',
        'Problems scope must resolve to an open Eclipse project',
        'WorkspaceResourceSecurity.isReadableInProject',
    ):
        if marker not in fallback_executor:
            fail(f"workspace Eclipse tool fallback is missing {marker}")
    for marker in (
        'cleanProjectBuildTool',
        'preference.toolCleanProjectBuild',
        'PreferenceConstants.TOOL_CLEAN_PROJECT_BUILD',
    ):
        if marker not in preference:
            fail(f"clean project build preference UI is missing {marker}")
    for marker in (
        'The clean build tool requires the root path of one selected Eclipse project',
        'projectScope.projects().stream().noneMatch',
    ):
        if marker not in view:
            fail(f"clean build working-project restriction is missing {marker}")
    for marker in ('params.put("dynamicTools"', 'List<Map<String, Object>> dynamicTools'):
        if marker not in client:
            fail(f"App Server dynamicTools integration is missing {marker}")
    for marker in ('"item/tool/call"', '"dynamicToolCall"', '"eclipse_ide"'):
        if marker not in mock or marker not in smoke:
            fail(f"dynamic tool E2E fixture is missing {marker}")
    ui_verify = read("tools/verify-ui-runtime.sh")
    if "EclipseToolRegistry.java" not in ui_verify:
        fail("UI static verification must compile EclipseToolRegistry.java")
    if not (ROOT / "tools/verify-java-syntax.py").is_file():
        fail("full Java syntax validation script is missing")


def verify_055_interaction_and_context_mode() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    resolver = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseContextResolver.java")
    renderer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ChatTranscriptRenderer.java")
    markdown = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ConversationMarkdown.java")
    palette = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPalette.java")
    theme = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiTheme.java")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    runtime = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ContextModeRuntime.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    instructions = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ContextModeInstructions.java")
    transcript = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ThreadTranscriptFormatter.java")
    tools = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/ToolsPlugin.java")
    ui_manifest = read("plugins/jp.updateit.editroom.mcchappy.ui/META-INF/MANIFEST.MF")

    if "final String message =" not in view:
        fail("0.7.7 send payload must be captured in a final local variable before async callbacks")
    if "message = ContextModeInstructions.augment(message)" in view:
        fail("0.7.7 send payload must not be reassigned before lambda capture")

    for required in (
        "LocalSelectionTransfer",
        "FileTransfer.getInstance()",
        "configureAttachmentDrop(prompt)",
        "attachmentsFromWorkbenchSelection",
        "attachmentsFromPaths",
        "attachmentsTable.addListener(SWT.DefaultSelection, event -> openSelectedAttachment())",
        "IDE.openEditor(page, workspaceFile, true)",
        "IDE.openEditorOnFileStore(page, store)",
        "event.keyCode == SWT.DEL || event.keyCode == SWT.BS",
        'modeCombo.setItems(modeItems())',
        "SWT.TRAVERSE_TAB_PREVIOUS",
        "mainSash.setMaximizedControl",
        "historyToggleButton",
        "ContextModeInstructions.augment(baseMessage)",
    ):
        if required not in view:
            fail(f"0.7.7 View interaction is missing {required}")
    for required in (
        "ITreeContentProvider",
        "collectMarkers",
        "attachmentsFromWorkbenchSelection",
        "record Attachment(String label, String content, Path sourcePath)",
        "sourcePath = sourcePath == null ? null : sourcePath.toAbsolutePath().normalize()",
        "content.toString(), localPath",
        "MAX_PROBLEMS",
        "all descendants",
    ):
        if required not in resolver:
            fail(f"0.7.7 context resolver is missing {required}")
    prompt_block = view[view.index("prompt.addListener(SWT.KeyDown"):view.index("Composite sendRow")]
    key_down, separator, traverse = prompt_block.partition("prompt.addListener(SWT.Traverse")
    if not separator or key_down.count("toggleMode();") != 1 or "toggleMode();" in traverse:
        fail("Shift+Tab must toggle exactly once in KeyDown and never in Traverse")
    shift_tab = "event.keyCode == SWT.TAB && (event.stateMask & SWT.SHIFT) != 0"
    _, shift_branch, shift_actions = key_down.partition(shift_tab)
    shift_actions, _, tail = shift_actions.partition("return;")
    if not shift_branch or not tail or not all(action in shift_actions for action in (
        "event.doit = false", "toggleMode();", "prompt.setFocus()",
    )):
        fail("Shift+Tab KeyDown must cancel the key, toggle mode and keep focus")
    _, previous_tab, previous_actions = traverse.partition("if (event.detail == SWT.TRAVERSE_TAB_PREVIOUS)")
    if not previous_tab or not all(action in previous_actions for action in (
        "event.detail = SWT.TRAVERSE_NONE", "event.doit = false",
    )):
        fail("Shift+Tab Traverse must suppress backward focus traversal")
    for required in (
        "CodexPalette",
        "setLineBackground",
        "headerForeground",
        "codeForeground",
        "case ASSISTANT -> null",
        "range.block() ? null : codeBackground",
        "styleCodeBlockLines",
        "text.setLineBackground(startLine, lineCount, codeBackground)",
    ):
        if required not in renderer:
            fail(f"high-contrast renderer is missing {required}")
    for required in (
        "record CodeRange(int start, int length, boolean block, String info, boolean closed)",
        "true, fenceInfo, true)",
        "true, fenceInfo, false)",
        "new CodeRange(codeStart, output.length() - codeStart, false)",
        "if (fence != null)",
        "run.startsWith(fence) && info.isEmpty()",
    ):
        if required not in markdown:
            fail(f"fenced-code block projection is missing {required}")
    for required in (
        "contrastRatio",
        "darkPalette",
        "lightPalette",
        "rgb(232, 237, 244)",
        "rgb(12, 15, 21)",
    ):
        if required not in palette:
            fail(f"semantic UI palette is missing {required}")
    for required in (
        "applyTree",
        "setHeaderBackground",
        "setSelectionBackground",
        "palette.windowBackground()",
    ):
        if required not in theme:
            fail(f"full-view theme application is missing {required}")
    for required in (
        "preference.contextGroup",
        "preference.contextEnabled",
        "preference.detect",
        "preference.packageVersion",
    ):
        if required not in preference or required + '=' not in messages:
            fail(f"context-mode preference UI is missing localized control {required}")
    if "ContextModeRuntime.detectCommand()" not in preference:
        fail("context-mode preference UI is missing ContextModeRuntime.detectCommand()")
    for required in (
        'mcp_servers.',
        'tomlCliString(launch.command())',
        'context-mode@',
        'resolveCommand("npx")',
        'resolveCommand("bunx")',
        'resolveCommand("bun")',
        'List.of("x", packageName)',
        "managedBunInstaller",
        "findActiveInstalled",
        "startup_timeout_sec=120",
    ):
        if required not in runtime:
            fail(f"context-mode MCP configuration is missing {required}")
    if "ContextModeRuntime.resolve" not in service:
        fail("Codex App Server launch does not apply context-mode configuration")
    if "<codex-eclipse-context-mode>" not in instructions:
        fail("context-mode routing instruction markers are missing")
    if "ContextModeInstructions.strip" not in transcript:
        fail("hidden context-mode routing instruction is not stripped from history")
    if 'resolved("org.eclipse.jdt.core")' in tools:
        fail("optional IDE tools must not reject installed-but-not-started JDT bundles")
    if "org.eclipse.core.filesystem" not in ui_manifest:
        fail("context attachment editor opening requires org.eclipse.core.filesystem")


def verify_077_context_mode_disabled_by_default() -> None:
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    constants = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java")
    plugin = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPlugin.java")
    migration = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceMigrations.java")
    runtime = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ContextModeRuntime.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    regression = read("standalone/smoke/ContextModeRuntimeTestMain.java")

    if "defaults.putBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED, false)" not in initializer:
        fail("0.7.7 context-mode default must be disabled")
    if "CONTEXT_MODE_DISABLED_BY_DEFAULT_MIGRATED" not in constants:
        fail("0.7.7 context-mode migration marker is missing")
    if "PreferenceMigrations.apply(getPreferenceStore())" not in plugin:
        fail("0.7.7 must apply the one-time context-mode preference migration on startup")
    for marker in (
        "CONTEXT_MODE_DISABLED_BY_DEFAULT_MIGRATED",
        "setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, false)",
        "setValue(PreferenceConstants.CONTEXT_MODE_DISABLED_BY_DEFAULT_MIGRATED, true)",
    ):
        if marker not in migration:
            fail(f"0.7.7 context-mode one-time migration is missing {marker}")
    if "!store.getBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED)" not in runtime:
        fail("0.7.7 context-mode runtime must honor the post-migration user preference")
    if ".getBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED)" not in view:
        fail("0.7.7 prompt routing must honor the post-migration user preference")
    for marker in (
        "contextModeEnabled.addListener(SWT.Selection",
        "store.setValue(PreferenceConstants.CONTEXT_MODE_ENABLED, contextModeEnabled.getSelection())",
        "contextModeEnabled.setSelection(store.getBoolean(PreferenceConstants.CONTEXT_MODE_ENABLED))",
    ):
        if marker not in preference:
            fail(f"0.7.7 context-mode preference re-enable path is missing {marker}")
    for forbidden in (
        "CONTEXT_MODE_FORCED_DISABLED",
        "contextModeEnabled.setEnabled(false)",
    ):
        if forbidden in constants or forbidden in preference:
            fail(f"0.7.7 must not permanently lock context-mode after migration: {forbidden}")
    for marker in (
        "migration must disable a previously enabled context-mode setting",
        "a user must be able to re-enable context-mode after the one-time migration",
    ):
        if marker not in regression:
            fail(f"0.7.7 context-mode migration regression is missing {marker}")


def verify_078_latest_managed_runtime() -> None:
    installer = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexReleaseInstaller.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    resolver = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexExecutableResolver.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    startup = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexStartup.java")
    plugin_xml = read("plugins/jp.updateit.editroom.mcchappy.ui/plugin.xml")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    regression = read("standalone/smoke/ManagedRuntimeAutoDownloadTestMain.java")

    for required in (
        'DEFAULT_VERSION = "latest"',
        'findActiveInstalled()',
        'writeActiveVersion(release.version())',
        'is already up to date',
    ):
        if required not in installer:
            fail(f"0.8.7 latest managed installer is missing {required}")
    if "defaults.put(PreferenceConstants.MANAGED_VERSION, CodexReleaseInstaller.DEFAULT_VERSION)" not in initializer:
        fail("0.8.7 managed runtime preference must default to latest")
    for required in (
        "usesLatestManagedVersion()",
        "hasExecutableOverride()",
        'isLatestVersion(String version)',
    ):
        if required not in resolver:
            fail(f"0.8.7 managed runtime resolver is missing {required}")
    for required in (
        "refreshManagedRuntimeAtStartup()",
        "prepareLatestManagedRuntime()",
        'prepareManagedRuntime("latest")',
        'resolveManagedForPreference("latest")',
        "latestRuntimeCheck",
    ):
        if required not in service:
            fail(f"0.8.7 startup latest check is missing {required}")
    if "IStartup" not in startup or "refreshManagedRuntimeAtStartup()" not in startup:
        fail("0.8.7 Eclipse startup hook does not trigger the latest managed-runtime check")
    if 'point="org.eclipse.ui.startup"' not in plugin_xml or "CodexStartup" not in plugin_xml:
        fail("0.8.7 UI plugin does not register the Eclipse startup hook")
    for required in (
        'CodexExecutableResolver.isLatestVersion(requestedVersion)',
        '? "latest"',
        "normalizedManagedVersion",
    ):
        if required not in preference:
            fail(f"0.8.7 Preferences does not preserve latest mode: {required}")
    if "0.163.0 or latest (default)" not in messages:
        fail("0.8.7 managed runtime example must describe 0.163.0 and latest as the default")
    for required in (
        "verifyLatestStartupUpdate",
        "latest must remain the configured preference",
        "startup update check",
    ):
        if required not in regression:
            fail(f"0.8.7 latest startup regression is missing {required}")




def verify_082_swt_threading_boundary() -> None:
    scheduler = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SwtUiScheduler.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    renderer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ChatTranscriptRenderer.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    regression = read("standalone/smoke/SwtUiSchedulerTestMain.java")
    static_audit = read("tools/verify-swt-threading.py")

    for required in (
        "final class SwtUiScheduler",
        "Display.getCurrent() == display",
        "backend.asyncExec(scheduleTimer)",
        "backend.timerExec(Math.max(0, delayMillis)",
        "ownerAvailable.getAsBoolean()",
        "The unavailable callback must not touch SWT",
    ):
        if required not in scheduler:
            fail(f"0.8.7 SWT scheduler is missing {required}")

    for required in (
        "new SwtUiScheduler(uiDisplay, () -> !viewDisposed)",
        "uiTimer(ACTIVITY_UPDATE_INTERVAL_MILLIS",
        "uiTimer(STATUS_UPDATE_INTERVAL_MILLIS",
        "uiTimer(TRANSCRIPT_UPDATE_INTERVAL_MILLIS",
        "uiTimer(1_000",
        "viewDisposed = true",
    ):
        if required not in view:
            fail(f"0.8.7 CodexView SWT boundary is missing {required}")

    for required in (
        "new SwtUiScheduler(parent.getDisplay(), () -> !pageDisposed)",
        "preferenceUi(() ->",
        "pageDisposed = true",
    ):
        if required not in preference:
            fail(f"0.8.7 Preferences SWT boundary is missing {required}")

    for required in (
        "this.display = text.getDisplay()",
        "new SwtUiScheduler(display, () -> !closed)",
        "uiScheduler.async(() ->",
        "private volatile boolean tailStateSyncScheduled",
        "private volatile boolean closed",
    ):
        if required not in renderer:
            fail(f"0.8.7 renderer SWT boundary is missing {required}")

    if "Listener callbacks run on Codex transport/dispatcher threads" not in service:
        fail("0.8.7 listener callback thread contract is missing")

    for required in (
        "timerRegistrationIsMarshalledToUiThread",
        "timerCallbackHonorsOwnerDisposal",
        "rejectedDispatchUsesFallback",
        "disposedDisplayRejectsWorkWithoutThrowing",
        "timerExec invoked outside the UI thread",
    ):
        if required not in regression:
            fail(f"0.8.7 SWT scheduler regression is missing {required}")

    for required in (
        "direct timerExec is forbidden",
        "direct asyncExec is forbidden",
        "Display.getDefault is forbidden",
    ):
        if required not in static_audit:
            fail(f"0.8.7 SWT static audit is missing {required}")


def verify_083_transcript_and_inline_input() -> None:
    renderer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ChatTranscriptRenderer.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    tracker = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnActivityTracker.java")
    preferences = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    panel = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RequestUserInputPanel.java")
    support = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RequestUserInputSupport.java")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    renderer_regression = read("standalone/smoke/ChatTranscriptRendererTestMain.java")
    tracker_regression = read("standalone/smoke/TurnActivityTrackerTestMain.java")
    input_regression = read("standalone/smoke/RequestUserInputSupportTestMain.java")

    for required in (
        "MAX_TRANSCRIPT_CHARS = 16_000",
        "TARGET_TRANSCRIPT_CHARS = 10_000",
        "HISTORY_RENDER_BUDGET = 12_000",
        "STREAM_HEAD_CHARS = 2_000",
        "STREAM_TAIL_CHARS = 4_000",
        "DEFAULT_ACTIVITY_ROWS = 16",
        "setAutoScrollEnabled(boolean enabled)",
        "setOutputPendingListener",
        "jumpToLatest()",
        "restoreTopIndex",
        "return !text.isDisposed() && autoScrollEnabled",
        "return enabled;",
        "activitySectionStart",
        "TOGGLE_ALL_ROWS",
        "HeaderActionRange",
        "view.thinking.showAll",
        "view.thinking.showRecent",
        "view.thinking.rowsHidden",
        "expandedSectionIds",
        "retainedDetailProvider",
        "view.thinking.step.expand.tooltip",
    ):
        if required not in renderer:
            fail(f"0.8.7 transcript renderer is missing {required}")
    if "userDetachedFromTail" in renderer:
        fail("0.8.7 automatic scrolling must be controlled only by Follow output")

    for required in (
        "autoScrollButton",
        "latestOutputButton",
        "updateLatestOutputButton",
        "PreferenceConstants.CHAT_AUTO_SCROLL",
        "showInlineUserInput",
        "completeInlineUserInput",
        "RequestUserInputPanel",
        "contextModeCalls",
        "updateContextModeActivity",
        "activity.contextModeSummary",
        "tracker.replaceWithSummary",
        "TRANSCRIPT_UPDATE_INTERVAL_MILLIS = 150",
        "ACTIVITY_UPDATE_INTERVAL_MILLIS = 1_000",
        "turnActivity.detailProviderSnapshot()",
    ):
        if required not in view:
            fail(f"0.8.7 Chat View is missing {required}")
    native_start = view.index("    private void showInlineUserInput(")
    native_end = view.index("    private void completeInlineUserInput(", native_start)
    if "RequestUserInputDialog" in view[native_start:native_end]:
        fail("request_user_input must retain the inline, nonmodal native panel")
    question_dialog = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RequestUserInputDialog.java")
    if "if (conversationReply) setBlockOnOpen(false);" not in question_dialog:
        fail("Explicit prose-reply dialogs must not block the Eclipse event loop")

    if "CHAT_AUTO_SCROLL" not in preferences:
        fail("0.8.7 preference constants are missing CHAT_AUTO_SCROLL")
    if "putBoolean(PreferenceConstants.CHAT_AUTO_SCROLL, true)" not in initializer:
        fail("0.8.7 Follow output preference default is missing")

    for required in (
        "extends Composite",
        "stepLabel",
        "previousButton",
        "nextButton",
        "showStep(",
        "moveStep(",
        "autoAdvanceFrom(",
        "uiScheduler.async(() -> autoAdvanceFrom(generation, sourceStep), () -> { });",
        "requestInput.step",
        "requestInput.previous",
        "requestInput.next",
        "RequestUserInputSupport.response",
        "installKeyboardSupport",
    ):
        if required not in panel:
            fail(f"0.8.7 step-based request input panel is missing {required}")
    if "ScrolledComposite" in panel:
        fail("0.8.7 request input must render one step without an internal scrolling form")
    for required in (
        "shouldAutoAdvanceOption",
        "none of the above",
        "other",
        "その他",
    ):
        if required not in support:
            fail(f"0.8.7 request input auto-advance policy is missing {required}")

    for required in (
        "MAX_SUMMARY_SECTIONS = 256",
        "MAX_DETAIL_SECTIONS = 24",
        "SECTION_HEAD_CHARS = 1_000",
        "SECTION_TAIL_CHARS = 3_000",
        "SUMMARY_CHARS = 180",
        "replaceWithSummary",
        "completeWithSummary",
        "releaseDetails",
        "detailProviderSnapshot",
        '"[]".equals(normalized)',
        '"{}".equals(normalized)',
    ):
        if required not in tracker:
            fail(f"0.8.7 activity summary/detail boundary is missing {required}")

    for required in (
        "view.autoScroll",
        "view.autoScroll.tooltip",
        "view.latestOutput",
        "requestInput.step",
        "requestInput.previous",
        "requestInput.next",
        "activity.contextModeSummary",
        "view.thinking.showAll",
        "view.thinking.showRecent",
        "view.thinking.rowsHidden",
        "view.thinking.step.expand.tooltip",
    ):
        if required not in messages:
            fail(f"0.8.7 UI messages are missing {required}")

    for required in (
        "Follow output must remain the only automatic-scroll permission flag",
        "Disabled following must prohibit automatic scrolling at every scrollbar position",
        "Expanded Thinking must default to the latest sixteen summary rows",
        "Show all rows must expose the complete retained summary history",
        "Expanded Thinking must initially render only a compact operation row",
    ):
        if required not in renderer_regression:
            fail(f"0.8.7 renderer regression is missing {required}")
    for required in (
        "Structural empty arrays must not become visible Thinking rows",
        "A blank completion must preserve the streamed one-line summary",
        "Summary history must outlive the smaller retained-detail window",
        "Context-mode expansion must expose detail content distinct from the summary",
    ):
        if required not in tracker_regression:
            fail(f"0.8.7 activity regression is missing {required}")
    for required in (
        "A normal radio selection must advance to the next question",
        "NONE-style choices must stay on the current step",
        "Other must stay on the current step for free-form input",
    ):
        if required not in input_regression:
            fail(f"0.8.7 request input regression is missing {required}")

    for required in (
        "view.message.copy",
        "view.message.copy.tooltip",
        "view.message.copied",
        "activity.working",
    ):
        if required not in messages:
            fail(f"0.8.7 copy/working UI messages are missing {required}")
    for required in (
        "isCopyableRole",
        "messageBlocks",
        "messageActionAt",
        "copyMessage",
        "clipboard.setContents",
        "clipboard.dispose()",
    ):
        if required not in renderer:
            fail(f"0.8.7 per-message clipboard support is missing {required}")
    for required in (
        "ensureWorkingPlaceholder",
        "WORKING_PLACEHOLDER_KEY",
    ):
        if required not in tracker:
            fail(f"0.8.7 silent-turn activity placeholder is missing {required}")
    for required in (
        "User prompts must expose a per-message copy action",
        "Codex answers must expose a per-message copy action",
    ):
        if required not in renderer_regression:
            fail(f"0.8.7 copy action regression is missing {required}")
    for required in (
        "An otherwise silent turn must expose one bounded working placeholder",
        "The first real activity must replace, not accumulate beside, the placeholder",
    ):
        if required not in tracker_regression:
            fail(f"0.8.7 working placeholder regression is missing {required}")


def verify_060_changed_file_review() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    support = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/FileChangeSupport.java")
    compare = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexCompareEditorInput.java")
    diff = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/UnifiedDiffApplier.java")
    core_verify = read("tools/verify-core.sh")

    for marker in (
        "createChangedFilesPane(pane)",
        'state.setText("State")',
        'path.setText("Path — double-click to compare")',
        "SWT.DefaultSelection",
        "showChangedFiles(completedThreadId)",
        "HistoricalReviewUi.openThread",
        '"Changed files (" + reviews.size()',
    ):
        if marker not in view:
            fail(f"0.7.7 changed-file review UI is missing {marker}")

    for marker in (
        "record Review(",
        "captureOriginals",
        "mergeCompletedReviews",
        "reviewsForThread",
        "openReviewCompare",
        '"Before Codex"',
        '"After Codex"',
        "MAX_COMPARE_BYTES",
    ):
        if marker not in support:
            fail(f"0.7.7 file review support is missing {marker}")

    if "setLeftEditable(false)" not in compare or "setRightEditable(false)" not in compare:
        fail("completed-file compare must remain read-only")
    if "reverseApply" not in diff or "UnifiedDiffReviewTestMain" not in core_verify:
        fail("completed-file compare fallback must have a regression-tested reverse diff")
    for forbidden in ("Keep File", "Reject File", "Keep Hunk", "Reject Hunk"):
        if forbidden in view or forbidden in support:
            fail(f"0.7.7 review UI must not add approval workflow: {forbidden}")



def verify_061_weekly_rate_limit() -> None:
    schema = read("protocol/schema/codex-eclipse-selected.schema.json")
    client = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexAppServerClient.java")
    support = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/RateLimitSupport.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    core_verify = read("tools/verify-core.sh")

    for marker in ("RateLimitWindow", "RateLimitSnapshot", "RateLimitsReadResult", "windowDurationMins", "resetsAt"):
        if marker not in schema:
            fail(f"0.7.7 rate-limit DTO projection is missing {marker}")
    if 'connection.request("account/rateLimits/read"' not in client:
        fail("0.7.7 core client does not request account/rateLimits/read")
    if "accountRateLimitsRead" not in service:
        fail("0.7.7 UI service does not expose rate-limit reads")
    for marker in (
        'weeklyLimitLabel.setVisible(false);',
        '"account/rateLimits/updated".equals(method)',
        "refreshRateLimits()",
        'weeklyLimitLabel.setText(UiMessages.text("view.weekly.value", remaining, resetShortText(weekly)))',
        'new GridData(FIVE_HOUR_GAUGE_WIDTH, SWT.DEFAULT)',
        'WEEKLY_WARNING_REMAINING_PERCENT = 25',
        "RATE_LIMIT_RESET_FULL",
    ):
        if marker not in view:
            fail(f"0.7.7 weekly rate-limit UI is missing {marker}")
    for marker in ("MIN_WEEKLY_WINDOW_MINUTES", "MAX_WEEKLY_WINDOW_MINUTES", "remainingPercent"):
        if marker not in support:
            fail(f"0.7.7 weekly window selection is missing {marker}")
    if "RateLimitSupportTestMain" not in core_verify:
        fail("0.7.7 weekly window selection lacks a core regression test")


def verify_062_slash_commands() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    support = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SlashCommandSupport.java")
    test = read("standalone/smoke/SlashCommandSupportTestMain.java")
    verify_sh = read("tools/verify-all.sh")
    verify_ps1 = read("tools/verify-all.ps1")

    for marker in (
        'UiMessages.bindMessage(prompt, "view.prompt.message")',
        "prompt.addListener(SWT.Modify",
        "updateSlashCommandSuggestions()",
        "SWT.ARROW_UP",
        "SWT.ARROW_DOWN",
        "SWT.TRAVERSE_TAB_NEXT",
        "applySelectedSlashCommand()",
        "SlashCommandSupport.parse(userText)",
        "SlashCommandSupport.looksLikeCommand(userText)",
        "executeSlashCommand(slash)",
        'case "plan"',
        'case "agent"',
        'case "review"',
        'case "status"',
    ):
        if marker not in view:
            fail(f"0.7.7 slash command UI is missing {marker}")

    for marker in (
        "static List<Command> suggestions",
        "static ParsedCommand parse",
        'new Command("help"',
        'new Command("plan"',
        'new Command("status"',
        "String completion()",
    ):
        if marker not in support:
            fail(f"0.7.7 slash command catalog is missing {marker}")

    if 'SlashCommandSupport.suggestions("/")' not in test:
        fail("0.7.7 slash command catalog lacks a / suggestion regression test")
    if "verify-slash-commands.sh" not in verify_sh:
        fail("Unix verification does not run slash command tests")
    if "verify-slash-commands.ps1" not in verify_ps1:
        fail("Windows verification does not run slash command tests")



def verify_064_eclipse_tool_reliability() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    registry = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseToolRegistry.java")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    activator = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/ToolsPlugin.java")
    fallback = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/WorkspaceProblemsToolProvider.java")
    registry_test = read("standalone/smoke/EclipseToolRegistryTestMain.java")
    verify_sh = read("tools/verify-ui-runtime.sh")
    verify_ps1 = read("tools/verify-ui-runtime.ps1")

    for marker in (
        "threadToolSignature",
        "EclipseToolRegistry.registrationSignature",
        "service.isConnected()",
        "service.readThreadWindow(requestedThreadId)",
        'case "tools"',
        "testEclipseTools()",
        "dynamicToolFailure",
    ):
        if marker not in view:
            fail(f"0.7.7 Eclipse tool thread lifecycle fix is missing {marker}")

    for marker in (
        "configuredTools",
        "registrationSignature",
        "unavailableConfiguredTools",
        "configured.isEmpty()",
        "INSPECT_DEPENDENCIES",
        "GET_PROBLEMS",
    ):
        if marker not in registry:
            fail(f"0.7.7 Eclipse tool registration model is missing {marker}")

    for marker in (
        "WorkspaceProblemsToolProvider",
        "falling back to workspace Problems and project-build access",
        "registerService(DynamicToolProvider.class",
    ):
        if marker not in activator:
            fail(f"0.7.7 optional provider fallback is missing {marker}")

    for marker in (
        "IMarker.PROBLEM",
        "EclipseDynamicTools.GET_PROBLEMS",
        "only get_problems and clean_project_build can run",
    ):
        if marker not in fallback:
            fail(f"0.7.7 Problems-only provider is missing {marker}")

    if "dependenciesTool.setSelection(true)" not in preference or "problemsTool.setSelection(true)" not in preference:
        fail("0.7.7 master tool opt-in must select read-only defaults")
    if "master-only opt-in must enable the read-only defaults" not in registry_test:
        fail("0.7.7 Eclipse tool registry regression test is incomplete")
    if "EclipseToolRegistryTestMain.java" not in verify_sh or "EclipseToolRegistryTestMain.java" not in verify_ps1:
        fail("0.7.7 Eclipse tool registry test must run on Unix and Windows")



def verify_066_windows_login_and_release_notes() -> None:
    root_release_notes = sorted(ROOT.glob("RELEASE_NOTES_*.md"))
    if root_release_notes:
        fail("release notes must be stored under release-notes/: "
             + ", ".join(path.name for path in root_release_notes))
    release_dir = ROOT / "release-notes"
    if not release_dir.is_dir():
        fail("release-notes directory is missing")

    command_source = read(
        "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexCommand.java")
    for marker in (
        "List.of()",
        'List.of("--listen", "stdio://")',
        'List.of("--stdio")',
        "appServerCommands",
    ):
        if marker not in command_source:
            fail(f"0.7.7 App Server launch fallback is missing {marker}")

    connection_source = read(
        "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/JsonRpcConnection.java")
    for marker in ("stderrTail", "App Server stderr:", "exitFailureMessage"):
        if marker not in connection_source:
            fail(f"0.7.7 App Server exit diagnostics are missing {marker}")

    client_source = read(
        "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexAppServerClient.java")
    if "loginChatGptDeviceCode" not in client_source or "chatgptDeviceCode" not in client_source:
        fail("0.7.7 ChatGPT device-code login request is missing")

    service_source = read(
        "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    for marker in (
        "loginChatGptDeviceCode",
        "retrying with ChatGPT device code",
        "appServerCommands",
        "standalone App Server executable cannot receive the filesystem permission profile",
    ):
        if marker not in service_source:
            fail(f"0.7.7 Windows login fallback is missing {marker}")

    preference_source = read(
        "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    view_source = read(
        "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    for relative, source in (("preferences", preference_source), ("view", view_source)):
        for marker in ("verificationUrl()", "userCode()", "Program.launch"):
            if marker not in source:
                fail(f"0.7.7 {relative} login UI is missing {marker}")

    verify_core_sh = read("tools/verify-core.sh")
    verify_core_ps1 = read("tools/verify-core.ps1")
    for marker in ("JsonRpcExitDiagnosticsTestMain",):
        if marker not in verify_core_sh or marker not in verify_core_ps1:
            fail("0.7.7 stderr diagnostic regression test must run on Unix and Windows")



def verify_067_context_mode_runner_validation() -> None:
    runtime = read(
        "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ContextModeRuntime.java")
    for marker in (
        "isSupportedLauncher",
        "isSupportedPackageRunner",
        "isNpx",
        "Unsupported context-mode package runner",
        'packageArguments = "--yes " + packageName',
        'packageArguments = "x " + packageName',
        "Older preferences could accidentally retain the Codex executable",
    ):
        if marker not in runtime:
            fail(f"0.7.7 context-mode runner validation is missing {marker}")
    if 'return new Launch(executable.toString(), List.of("--yes", packageName)' not in runtime:
        fail("0.7.7 npx direct launch must retain --yes")
    if 'return new Launch(executable.toString(), List.of(packageName)' not in runtime:
        fail("0.7.7 bunx direct launch must not receive --yes")

    regression = read("standalone/smoke/ContextModeRuntimeTestMain.java")
    for marker in (
        "codex.exe must not be accepted",
        "bunx must not receive the npx-only --yes flag",
        "codex.exe must be rejected instead of receiving --yes",
    ):
        if marker not in regression:
            fail(f"0.7.7 context-mode regression test is missing {marker}")

    verify_sh = read("tools/verify-ui-runtime.sh")
    verify_ps1 = read("tools/verify-ui-runtime.ps1")
    if "ContextModeRuntimeTestMain.java" not in verify_sh or "ContextModeRuntimeTestMain.java" not in verify_ps1:
        fail("0.7.7 context-mode runner regression must run on Unix and Windows")


def verify_068_windows_context_mode_argument_isolation() -> None:
    runtime = read(
        "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ContextModeRuntime.java")
    for marker in (
        "Do not inject a cmd.exe/npx command line",
        "isWindowsNativeLauncher",
        "resolvePackageRunner",
        "compact TOML literal strings",
        "mcp_servers.context-mode.command=",
        "tomlCliString",
        "configOverridesForTest",
    ):
        if marker not in runtime:
            fail(f"0.7.7 Windows Context-mode argument isolation is missing {marker}")

    service = read(
        "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    for marker in (
        "App Server rejected optional context-mode startup configuration",
        "retrying without context-mode",
        "disabledContextMode",
    ):
        if marker not in service:
            fail(f"0.7.7 optional Context-mode startup recovery is missing {marker}")

    regression = read("standalone/smoke/ContextModeRuntimeTestMain.java")
    for marker in (
        "Windows-safe config override must not contain nested double quotes",
        "Windows-safe Bun config must not leak npx-only --yes",
        "Windows must not inject npx.cmd into Codex CLI config overrides",
        "npx-only --yes must never become a top-level Codex CLI argument",
    ):
        if marker not in regression:
            fail(f"0.7.7 Windows Context-mode regression test is missing {marker}")



def verify_069_turn_latency_and_hidden_new_thread() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    plugin = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPlugin.java")
    tracker = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/TurnLatencyTracker.java")
    regression = read("standalone/smoke/TurnLatencyTrackerTestMain.java")
    verify_sh = read("tools/verify-ui-runtime.sh")
    verify_ps1 = read("tools/verify-ui-runtime.ps1")

    for marker in (
        "newThreadButton = new Button(toolbar, SWT.PUSH)",
        "data.exclude = !visible",
        "turnLatency.begin(previous == null)",
        "turnLatency.markThreadReady()",
        "turnLatency.markTurnStarted()",
        "turnLatency.markFirstOutput()",
        "TurnLatencyTracker.Snapshot timing = turnLatency.complete()",
        "lastTurnTiming",
    ):
        if marker not in view:
            fail(f"0.7.7 latency/history UI is missing {marker}")
    if "logInfo" not in plugin or "IStatus.INFO" not in plugin:
        fail("0.7.7 turn timing must be written to the Eclipse log at INFO")
    for marker in (
        "System::nanoTime",
        "LongSupplier",
        "first output",
        "thread ready",
        "turn accepted",
        "turn started",
    ):
        if marker not in tracker:
            fail(f"0.7.7 TurnLatencyTracker is missing {marker}")
    for forbidden in ("Thread.sleep", "ScheduledExecutor", "Timer"):
        if forbidden in tracker:
            fail(f"0.7.7 latency diagnostics must not add blocking timing logic: {forbidden}")
    if "first-output timing mismatch" not in regression or "10.00 s" not in regression:
        fail("0.7.7 turn latency deterministic regression is incomplete")
    if "TurnLatencyTrackerTestMain.java" not in verify_sh or "TurnLatencyTrackerTestMain.java" not in verify_ps1:
        fail("0.7.7 turn latency regression must run on Unix and Windows")


def verify_0610_history_default_and_tool_bootstrap() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    support = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/EclipseToolSupport.java")
    activator = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/ToolsPlugin.java")
    manifest = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/META-INF/MANIFEST.MF")

    for marker in (
        'UiMessages.bindText(historyToggleButton, "view.history.show")',
        'historyToggleButton.setSelection(false)',
        'mainSash.setMaximizedControl(chatPane)',
        'if (isThreadHistoryVisible())',
    ):
        if marker not in view:
            fail(f"0.7.7 History-default-hidden behavior is missing {marker}")

    if "Bundle-ActivationPolicy: lazy" in manifest:
        fail("0.7.7 service-only Eclipse tools bundle must not use lazy activation")
    if " org.eclipse.swt," not in manifest:
        fail("0.7.7 Eclipse tools bundle must explicitly require org.eclipse.swt")

    for marker in (
        "TOOLS_BUNDLE",
        "TOOLS_ACTIVATOR",
        "bundle.loadClass(TOOLS_ACTIVATOR)",
        "bundle.start(Bundle.START_TRANSIENT)",
        "recoverProviderDirectly",
        "createProviderForRecovery",
        "Bundle state:",
        "ownsProvider",
    ):
        if marker not in support and marker not in activator:
            fail(f"0.7.7 Eclipse tool provider recovery is missing {marker}")

    if "provider recovered directly" not in support:
        fail("0.7.7 provider diagnostics must report a direct recovery")


def verify_070_language_tooltip_and_plan_handoff() -> None:
    constants = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    preference = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    language = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/UiLanguage.java")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    messages_ja = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages_ja.properties")
    handoff = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PlanHandoff.java")
    dialog = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PlanImplementationDialog.java")
    handoff_test = read("standalone/smoke/PlanHandoffTestMain.java")
    verify_sh = read("tools/verify-ui-runtime.sh")
    verify_ps1 = read("tools/verify-ui-runtime.ps1")

    for marker in (
        "UI_LANGUAGE_SYSTEM",
        "UI_LANGUAGE_ENGLISH",
        "UI_LANGUAGE_JAPANESE",
    ):
        if marker not in constants or marker not in language:
            fail(f"0.7.7 UI language support is missing {marker}")
    if "PreferenceConstants.UI_LANGUAGE_SYSTEM" not in initializer:
        fail("0.7.7 system-default UI language is not configured as the default")
    for marker in (
        "preference.language.system",
        "preference.language.english",
        "preference.language.japanese",
        "previewLanguage(selectedUiLanguage())",
    ):
        if marker not in preference:
            fail(f"0.7.7 UI language selector is missing {marker}")

    def keys(text: str) -> set[str]:
        result: set[str] = set()
        for line in text.splitlines():
            stripped = line.strip()
            if stripped and not stripped.startswith(("#", "!")) and "=" in stripped:
                result.add(stripped.split("=", 1)[0])
        return result

    english_keys = keys(messages)
    japanese_keys = keys(messages_ja)
    if english_keys != japanese_keys:
        missing_ja = sorted(english_keys - japanese_keys)
        missing_en = sorted(japanese_keys - english_keys)
        fail(f"0.7.7 message bundle mismatch; missing ja={missing_ja}, missing en={missing_en}")
    if any(ord(ch) > 127 for ch in messages_ja):
        fail("messages_ja.properties must remain ASCII with Unicode escapes")
    for marker in (
        "view.mode.tooltip=Press Shift+Tab",
        "plan.confirm.same=Implement in this context",
        "plan.confirm.new=Implement in a new context",
        "plan.confirm.none=Do nothing",
    ):
        if marker not in messages:
            fail(f"0.7.7 localized UI messages are missing {marker}")

    for marker in (
        "new ToolTip(modeCombo.getShell()",
        "addFilter(SWT.MouseMove",
        "showModeToolTip(displayBounds)",
        "modeToolTip.setVisible(true)",
    ):
        if marker not in view:
            fail(f"0.7.7 reliable Agent/Plan hover tooltip is missing {marker}")

    for marker in (
        '"plan".equals(completedMode)',
        "successfulCompletion",
        "showPlanImplementationChoices(finalizedPlan)",
        "PlanImplementationDialog",
        "PlanHandoff.sameContextInstruction()",
        "PlanHandoff.newContextInstruction(plan)",
    ):
        if marker not in view:
            fail(f"0.7.7 Plan completion handoff is missing {marker}")
    for marker in ("SAME_CONTEXT", "NEW_CONTEXT", "DO_NOTHING"):
        if marker not in dialog:
            fail(f"0.7.7 Plan decision dialog is missing {marker}")
    for marker in ("<proposed_plan>", "<approved_plan>", "normalizePlan"):
        if marker not in handoff:
            fail(f"0.7.7 Plan handoff implementation is missing {marker}")
    if "PLAN HANDOFF TEST PASSED" not in handoff_test:
        fail("0.7.7 Plan handoff regression test is incomplete")
    if "PlanHandoffTestMain.java" not in verify_sh or "PlanHandoffTestMain.java" not in verify_ps1:
        fail("0.7.7 Plan handoff regression must run on Unix and Windows")



def verify_071_connection_and_collapsed_activity() -> None:
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    renderer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ChatTranscriptRenderer.java")
    formatter = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ThreadTranscriptFormatter.java")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    ui_verify = read("tools/verify-ui-runtime.sh")
    chat_verify = read("tools/verify-chat-renderer.py")

    for marker in (
        "activeConnectionToken",
        "lifecycleGeneration",
        "attemptGeneration != lifecycleGeneration",
        "activeConnectionToken != connectionToken",
        "if (connecting != attempt)",
    ):
        if marker not in service:
            fail(f"0.7.7 connection lifecycle hardening is missing {marker}")
    for marker in (
        "startTurnPresentation(compact ? selectedMode() : mode)",
        "completeTurnPresentation(completedMillis)",
        "TurnTimingStore",
        "turnTimingStore.put",
        "activityAppend(itemId(params)",
        '"item/mcpToolCall/progress"',
        '"commentary".equals(phase)',
    ):
        if marker not in view:
            fail(f"0.7.7 collapsed activity integration is missing {marker}")
    for marker in (
        "renderTurns",
        "beginActivity",
        "updateActivity",
        "completeActivity",
        "handleActivityClick",
        "formatElapsed",
        'UiMessages.text("view.thinking")',
    ):
        if marker not in renderer:
            fail(f"0.7.7 collapsed transcript renderer is missing {marker}")
    for marker in (
        "record TurnTranscript",
        '"commentary".equals(phase)',
        'case "mcpToolCall"',
        'case "dynamicToolCall"',
    ):
        if marker not in formatter:
            fail(f"0.7.7 historical activity projection is missing {marker}")
    for marker in (
        "view.thinking=Thinking...",
        "activity.reasoning=",
        "activity.command=",
        "activity.mcp=",
    ):
        if marker not in messages:
            fail(f"0.7.7 activity localization is missing {marker}")
    for marker in (
        "ProjectScopeReconnectTestMain.java",
        "TurnActivityTrackerTestMain.java",
        "TurnTimingStoreTestMain.java",
    ):
        if marker not in ui_verify:
            fail(f"0.7.7 UI regression verification is missing {marker}")
    if "ChatTranscriptRendererTestMain" not in chat_verify:
        fail("0.7.7 elapsed-label renderer test is missing")



def verify_072_request_input_and_default_mode() -> None:
    client = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexAppServerClient.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    support = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RequestUserInputSupport.java")
    dialog = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/RequestUserInputDialog.java")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    mock = read("standalone/mock-app-server.py")
    smoke = read("standalone/smoke/SmokeTestMain.java")
    support_test = read("standalone/smoke/RequestUserInputSupportTestMain.java")
    verify_sh = read("tools/verify-ui-runtime.sh")
    verify_ps1 = read("tools/verify-ui-runtime.ps1")

    for marker in (
        'ITEM_METHOD = "item/tool/requestUserInput"',
        'Map.of("answers", normalized)',
        'USER_NOTE_PREFIX = "user_note: "',
        'record Question(',
        'record Request(',
    ):
        if marker not in support:
            fail(f"0.7.7 request_user_input protocol support is missing {marker}")
    for marker in (
        "extends TitleAreaDialog",
        "SWT.RADIO",
        'UiMessages.text("requestInput.submit")',
        'UiMessages.text("requestInput.cancel")',
        "answerValues()",
    ):
        if marker not in dialog:
            fail(f"0.7.7 request_user_input dialog is missing {marker}")
    for marker in (
        "RequestUserInputSupport.handles(request.method())",
        "showInlineUserInput(inputRequest, result, requestIdKey(request.id()),",
        "completeInlineUserInput",
        "RequestUserInputSupport.emptyResponse()",
    ):
        if marker not in view:
            fail(f"0.7.7+ request_user_input dispatch is missing {marker}")
    for marker in (
        "requestInput.title=Codex needs input",
        "requestInput.submit=Submit answers",
        "requestInput.cancel=Continue without answering",
    ):
        if marker not in messages:
            fail(f"0.7.7 request_user_input localization is missing {marker}")

    for marker in (
        '"default".equals(normalizedMode)',
        'settings.put("developer_instructions", null)',
        'serviceTierForTurn',
    ):
        if marker not in client:
            fail(f"0.7.7 Agent/Default collaboration reset is missing {marker}")
    for marker in (
        '"item/tool/requestUserInput"',
        '"PostgreSQL/Oracle compatible"',
        'mode not in ("plan", "default")',
        'Codex built-in collaboration instructions must be selected with null',
    ):
        if marker not in mock:
            fail(f"0.7.7 mock App Server regression is missing {marker}")
    for marker in (
        "requestUserInputSeen",
        "user input smoke",
        "implement after plan",
        "Default collaboration mode did not clear stale Plan behavior",
    ):
        if marker not in smoke:
            fail(f"0.7.7 App Server smoke regression is missing {marker}")
    if "REQUEST USER INPUT SUPPORT TEST PASSED" not in support_test:
        fail("0.7.7 request_user_input support regression is incomplete")
    for script in (verify_sh, verify_ps1):
        if "RequestUserInputSupportTestMain.java" not in script:
            fail("0.7.7 request_user_input regression must run on Unix and Windows")

def verify_074_history_resume_and_model_restore() -> None:
    client = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexAppServerClient.java")
    session = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ThreadSession.java")
    history = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ThreadHistoryPage.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    settings = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ThreadSettingsStore.java")
    smoke = read("standalone/smoke/SmokeTestMain.java")
    store_test = read("standalone/smoke/ThreadSettingsStoreTestMain.java")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    recovery = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ThreadHistoryRecovery.java")
    handoff = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PlanHandoff.java")
    mock = read("standalone/mock-app-server.py")

    for required in (
        "resumeThreadSession(String threadId, ProjectScope projectScope)",
        'params.put("excludeTurns", true)',
        'params.put("initialTurnsPage", Map.of(',
        '"itemsView", "summary"',
        'params.put("limit", RESUME_TURN_PAGE_LIMIT)',
        'connection.request("thread/items/list"',
        'connection.request("thread/turns/list"',
        "ThreadSession::fromMap",
    ):
        if required not in client:
            fail(f"0.7.7 full thread resume is missing {required}")
    if ".exceptionally(error -> session)" in client:
        fail("0.7.7 must not silently continue with an incomplete resumed thread")
    for required in (
        "record ThreadSession",
        'firstString(safe, thread, "model", "modelId", "model_id")',
        'firstString(safe, thread, "reasoningEffort", "reasoning_effort")',
    ):
        if required not in session:
            fail(f"0.7.7 thread session projection is missing {required}")
    for required in (
        "String model,",
        "String reasoningEffort)",
        'JsonValues.string(thread.get("model"))',
    ):
        if required not in history:
            fail(f"0.7.7 history model projection is missing {required}")
    for required in (
        "ThreadSettingsStore threadSettingsStore",
        "service.readThreadWindow(requestedThreadId)",
        "mergeRememberedSettings(session, remembered)",
        "currentThreadConfigurationSignature(store, projectScope)",
        "if (sameConfiguration)",
        "applyThreadSettings(loaded.model(), loaded.reasoningEffort())",
        "latestPlanFromTurns(transcript)",
        "PlanHandoff.resumedPlanInstruction(resumedPlanText, instruction)",
        "view.history.model",
    ):
        if required not in view:
            fail(f"0.7.7 history resume UI is missing {required}")
    for forbidden in (
        "service.resumeThread(entry.id(), selectedModel()",
        "configured.isEmpty() && desiredSignature.equals(threadToolSignature)",
    ):
        if forbidden in view:
            fail(f"0.7.7 history resume regression remains: {forbidden}")
    for required in (
        'List.of("sessions", "archived_sessions")',
        '"response_item"',
        '"compacted"',
        'raw.put("historyRecovered", true)',
        'System.getenv("CODEX_HOME")',
    ):
        if required not in recovery:
            fail(f"0.7.7 legacy rollout recovery is missing {required}")
    for required in (
        "<resumed_plan_context>",
        "<current_user_request>",
        "Agent/Default mode",
    ):
        if required not in handoff:
            fail(f"0.7.7 resumed Plan handoff is missing {required}")
    for required in (
        '"thr_paginated_plan"',
        '"thread/items/list"',
        '"thread/turns/list"',
        'params.get("excludeTurns") is not True',
    ):
        if required not in mock:
            fail(f"0.7.7 paginated history mock is missing {required}")
    if "MAX_ENTRIES = 2_000" not in settings or "thread-settings.properties" not in view:
        fail("0.7.7 thread model settings persistence is incomplete")
    if "THREAD SETTINGS STORE TEST PASSED" not in store_test:
        fail("0.7.7 thread settings persistence regression is incomplete")
    for required in (
        '"history-model".equals(historicalSession.model())',
        "Preserve this plan when the thread is resumed",
        '"history-model".equals(historicalEntry.model())',
        'resumeThreadSession("thr_paginated_plan", null)',
        "Recover paginated history",
        "Recover this pre-upgrade Plan",
        'Boolean.TRUE.equals(recovered.raw().get("historyRecovered"))',
    ):
        if required not in smoke:
            fail(f"0.7.7 history resume smoke test is missing {required}")
    if "view.history.model=Model" not in messages:
        fail("0.7.7 History model column is not localized")
    for required in (
        '"item/commandExecution/outputDelta"',
        '"item/reasoning/textDelta"',
        '"item/reasoning/summaryTextDelta"',
        '"item/fileChange/outputDelta"',
        '"item/fileChange/patchUpdated"',
        '"item/mcpToolCall/progress"',
        '"item/plan/delta"',
        '"thread/tokenUsage/updated"',
        '"thread/status/changed"',
        '"serverRequest/resolved"',
        'historyWindowTurnLimit',
    ):
        if required not in client + view:
            fail(f"0.8.7 App Server upstream alignment is missing {required}")


def verify_075_transcript_file_links() -> None:
    markdown = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ConversationMarkdown.java")
    renderer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ChatTranscriptRenderer.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    manifest = read("plugins/jp.updateit.editroom.mcchappy.ui/META-INF/MANIFEST.MF")
    messages = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties")
    messages_ja = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages_ja.properties")
    smoke = read("standalone/smoke/ConversationMarkdownTestMain.java")
    renderer_verify = read("standalone/renderer-stubs.json")

    for required in (
        "record FileLink",
        "RAW_FILE_REFERENCE",
        "parseMarkdownLink",
        "hasWebUriPrefix",
        "List<FileLink> fileLinks",
    ):
        if required not in markdown:
            fail(f"0.7.7 transcript file-link projection is missing {required}")
    for required in (
        "Consumer<FileLink> fileLinkHandler",
        "hasOpenModifier",
        "SWT.CTRL | SWT.MOD1",
        "SWT.UNDERLINE_LINK",
        "view.fileLink.tooltip",
        "updateFileLinkOffsets",
    ):
        if required not in renderer:
            fail(f"0.7.7 transcript file-link renderer is missing {required}")
    for required in (
        "this::openTranscriptFile",
        "parseTranscriptLocation",
        "transcriptFileCandidates",
        "currentProjectScope().allowsRead(resolved.path())",
        "ITextEditor",
        "selectAndReveal",
        "IDE.openEditorOnFileStore",
    ):
        if required not in view:
            fail(f"0.7.7 Eclipse editor file-link integration is missing {required}")
    if "org.eclipse.ui.workbench.texteditor" not in manifest:
        fail("0.7.7 UI manifest must require org.eclipse.ui.workbench.texteditor")
    for key in (
        "view.fileLink.tooltip=",
        "view.fileLink.notFound.title=",
        "view.fileLink.outsideScope.title=",
        "view.fileLink.opened=",
    ):
        if key not in messages or key not in messages_ja:
            fail(f"0.7.7 file-link localization is missing {key}")
    for required in (
        "windowsLink",
        "macReference",
        "relativeReference",
        "windowsBackslash",
        "fragmentReference",
        "rawWebUrl",
    ):
        if required not in smoke:
            fail(f"0.7.7 file-link regression test is missing {required}")
    for required in (
        "CURSOR_HAND",
        "UNDERLINE_LINK",
        "stateMask",
        "view.fileLink.tooltip",
    ):
        if required not in renderer_verify:
            fail(f"0.7.7 renderer verification stub is missing {required}")



def verify_090_workspace_file_open_policy() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    policy = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceFileOpenPolicy.java")
    smoke = read("standalone/smoke/WorkspaceFileOpenPolicyTestMain.java")
    verify_sh = read("tools/verify-ui-runtime.sh")
    verify_ps1 = read("tools/verify-ui-runtime.ps1")

    for required in (
        "WorkspaceFileOpenPolicy.canOpenAsWorkspaceFile",
        "workspaceFile.isAccessible()",
        "workspaceFile.getLocationURI()",
        "Files.isRegularFile(sourcePath)",
        "IDE.openEditorOnFileStore(page, store)",
        "Unable to open linked workspace file; retrying as a file store",
    ):
        if required not in view:
            fail(f"0.11.3 transcript file opener is missing {required}")
    for required in (
        '"file".equalsIgnoreCase(location.getScheme())',
        "Files.isRegularFile(mappedPath)",
        "Files.isSameFile(mappedPath, normalizedSource)",
        "catch (IOException | RuntimeException ignored)",
    ):
        if required not in policy:
            fail(f"0.11.3 workspace file open policy is missing {required}")
    for required in (
        "inaccessible workspace resources must be rejected",
        "workspace resources without a location URI must be rejected",
        "non-file workspace locations must be rejected",
        "a workspace resource mapped to a different file must be rejected",
        "missing physical files must be rejected",
    ):
        if required not in smoke:
            fail(f"0.11.3 workspace file open regression test is missing {required}")
    for verifier in (verify_sh, verify_ps1):
        if "WorkspaceFileOpenPolicy.java" not in verifier or "WorkspaceFileOpenPolicyTestMain.java" not in verifier:
            fail("0.11.3 workspace file open policy must be compiled by UI verification scripts")

def verify_zero_network_installer_sources() -> None:
    required = (
        "installer/README.txt",
        "installer/install-macos.command",
        "installer/uninstall-macos.command",
        "installer/install-linux.sh",
        "installer/uninstall-linux.sh",
        "installer/install-windows.ps1",
        "installer/uninstall-windows.ps1",
    )
    for relative in required:
        if not (ROOT / relative).is_file():
            fail(f"zero-network installer source is missing: {relative}")
    for relative in required[1:]:
        payload = read(relative).lower()
        for forbidden in (
            "http://",
            "https://",
            "curl ",
            "wget ",
            "invoke-webrequest",
            "org.eclipse.equinox.p2.director",
        ):
            if forbidden in payload:
                fail(f"zero-network installer must not access network or p2: {relative}: {forbidden}")
    install_text = "\n".join(read(relative) for relative in (
        "installer/install-macos.command",
        "installer/install-linux.sh",
        "installer/install-windows.ps1",
    ))
    if "dropins" not in install_text or "payload/mc-chappy" not in install_text.replace("\\", "/"):
        fail("zero-network installers must copy payload/mc-chappy into dropins")


def verify_wrapper() -> None:
    # Pin Maven 3.9.11; on Windows, keep the CMD launcher deliberately small.
    for relative in ('mvnw', 'mvnw.cmd', 'tools/bootstrap-maven.ps1',
                     'tools/test-windows-maven-wrapper.ps1'):
        if not (ROOT / relative).is_file():
            fail(f"Maven bootstrap file is missing: {relative}")
    mvnw = read("mvnw")
    mvnw_cmd = read("mvnw.cmd")
    bootstrap_ps1 = read("tools/bootstrap-maven.ps1")
    smoke_ps1 = read("tools/test-windows-maven-wrapper.ps1")
    for marker in (f"MAVEN_VERSION={MAVEN_VERSION}", "MAVEN_DISTRIBUTION_URL",
                   "-bin.tar.gz", "sha512", "verify_checksum"):
        if marker not in mvnw:
            fail(f"POSIX mvnw is missing {marker}")
    for marker in (f"apache-maven-{MAVEN_VERSION}", "tools\\bootstrap-maven.ps1",
                   "-NoProfile", "-NonInteractive", "-File", "call ", "%*",
                   "MAVEN_EXIT_CODE", "pushd", "popd"):
        if marker not in mvnw_cmd:
            fail(f"Windows mvnw.cmd is missing {marker}")
    if ' -Command ' in mvnw_cmd or '^\\' in mvnw_cmd:
        fail("Windows mvnw.cmd must not embed a CMD-escaped PowerShell command")
    for marker in (f"$MavenVersion = '{MAVEN_VERSION}'", "MAVEN_DISTRIBUTION_URL",
                   "-bin.zip", "Invoke-WebRequest", "Get-FileHash", "SHA512",
                   "Expand-Archive", "-LiteralPath", "Assert-Java21", "--version"):
        if marker not in bootstrap_ps1:
            fail(f"Windows Maven PowerShell bootstrap is missing {marker}")
    for marker in ("$env:ComSpec", "-B -ntp clean verify", "LASTEXITCODE", "37"):
        if marker not in smoke_ps1:
            fail(f"Windows Maven smoke test is missing {marker}")

    # Ensure a fresh clone always checks out launchers in the right format.
    attrs = read('.gitattributes')
    for marker in ('/mvnw.cmd text eol=crlf', '*.cmd text eol=crlf',
                   '*.bat text eol=crlf', '*.sh text eol=lf',
                   'mvnw text eol=lf'):
        if marker not in attrs:
            fail(f'Git checkout EOL rule is missing: {marker}')

    # LF-only .cmd files are not safe as Windows batch entry points. This was
    # shipped in v0.12.0 and caused CMD to misparse Maven's -B argument.
    for path in sorted(ROOT.rglob('*')):
        if not path.is_file() or path.suffix.lower() not in ('.cmd', '.bat'):
            continue
        data = path.read_bytes()
        if b'\n' not in data or data.replace(b'\r\n', b'').find(b'\n') != -1:
            fail(f"Windows batch file must have CRLF line endings: {path.relative_to(ROOT)}")



def verify_087_filesystem_access_policy() -> None:
    scope = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/ProjectScope.java")
    constants = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    preferences = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    workspace_scope = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/WorkspaceProjectScope.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    security = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/WorkspaceResourceSecurity.java")
    providers = read("plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/JdtEclipseToolProvider.java") + read(
        "plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/WorkspaceProblemsToolProvider.java")
    audit = read("docs/FILESYSTEM_ACCESS_POLICY_0.8.7.md")
    verifier = read("tools/verify-filesystem-access-policy.py")

    for required in (
        "ALLOW_OUTSIDE_WORKSPACE_READS",
        "defaults.putBoolean(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS, true)",
        "allowOutsideWorkspaceReads = new Button",
        "store.contains(PreferenceConstants.ALLOW_OUTSIDE_WORKSPACE_READS)",
    ):
        if required not in constants + initializer + preferences + workspace_scope:
            fail(f"0.8.7 external-read preference is missing {required}")
    for required in (
        "allowsRead(Path candidate)",
        "allowsWrite(Path candidate)",
        "allowsAllWrites",
        "':root'='read'",
        "externalRead=",
        "Never create, modify, delete",
    ):
        if required not in scope:
            fail(f"0.8.7 split filesystem scope is missing {required}")
    for forbidden in ("FALLBACK_PERMISSION_PROFILE", "compatibility permissions"):
        if forbidden in scope + service:
            fail(f"0.8.7 broad permission fallback remains: {forbidden}")
    for required in (
        "allowsRead",
        "allowsWrite",
        "allowsAllWrites",
        "__codexAllowOutsideWorkspaceReads",
        "__codexPathWritable",
    ):
        if required not in view:
            fail(f"0.8.7 UI scope routing is missing {required}")
    for required in (
        "requireReadableOpenProject",
        "requireWritableInsideOpenProject",
        "isReadableInProject",
        "requireSelectedProjectWrite",
    ):
        if required not in security + providers:
            fail(f"0.8.7 Eclipse tool boundary is missing {required}")
    for required in (
        "外部読み取りON（既定）",
        "workspace外",
        "選択プロジェクト",
        "読み取り",
        "書き込み",
    ):
        if required not in audit:
            fail(f"0.8.7 filesystem policy documentation is missing {required}")
    if "FILESYSTEM ACCESS POLICY VALIDATION PASSED" not in verifier:
        fail("0.8.7 filesystem policy verifier is missing")


def verify_turn_chronology() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    send = view.split("private boolean sendInstruction(", 1)[1].split(
        "private boolean executeSlashCommand(", 1)[0]
    prompt = send.find("chatRenderer.appendUser(run.submission().displayText())")
    thinking = send.find("startTurnPresentation(compact ? selectedMode() : mode)")
    start = send.find("turns.start(run)")
    if not (0 <= prompt < thinking < start):
        fail("A new turn must render user prompt -> Thinking before execution starts")
    opened = view.split("void openRun(", 1)[1].split("private void applyRunState(", 1)[0]
    prompt = opened.find("chatRenderer.appendUser(run.submission().displayText())")
    thinking = opened.find("startTurnPresentation(activeTurnMode)")
    replay = opened.find("for (RunEventJournal.Event event : snapshot.events())")
    if not (0 <= prompt < thinking < replay):
        fail("Reopening a running turn must render prompt -> Thinking -> retained output")
    # The synchronous openRun body must never depend on an RPC snapshot. The only
    # read is the asynchronous whole-conversation helper, which prepares closed turns
    # and leaves the run's own turn to the journal, so it cannot overwrite live events.
    open_body = opened.split("/** Whole-conversation data", 1)[0]
    if "readThread(" in open_body or "resumeThreadSession(" in open_body:
        fail("Live thread navigation must never depend on RPC snapshots")
    helper = view.split("/** Whole-conversation data", 1)[1].split("private void applyRunState(", 1)[0]
    if "resumeThreadSession(" in helper:
        fail("Whole-conversation loading must never resume a thread")
    if "withoutTurn(all, ownTurnId)" not in helper:
        fail("Whole-conversation loading must leave the run's own turn to the journal")
    renderer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ChatTranscriptRenderer.java")
    for marker in ("renderTurnsWithActiveTurn", "beginActivity(0L, Snapshot.empty())",
                   "appendUser(submittedPrompt)"):
        if marker not in renderer:
            fail(f"Reopened live turn display lost required behavior: {marker}")


def verify_active_steer_ui() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    required = (
        'case "steer" -> accepted = steerActiveTurn',
        'if (selectedRun != null && selectedRun.busy()) {',
        'steerActiveTurn(userText, userText)',
        '"compact".equals(selectedRun.submission().mode())',
        'if (steeringPending == run)',
        'run.recordLocalSteer(originalCommand)',
        'case "item/localSteer", "item/localUserInput" -> {',
        'flushPendingTranscriptUpdatesNow();',
        'case "item/localSteerRejected" -> chatRenderer.appendSystem',
        'turns.steer(run, instruction).whenComplete',
        'sendButton.setEnabled(!run.busy() || run.state() == CodexTurnCoordinator.State.RUNNING)',
        'sendButton.setEnabled(!compacting)',
        'setStatus(compacting ? "Codex is compacting context"',
    )
    for pattern in required:
        if pattern.replace("\\n", "\n") not in view:
            fail("Active-turn steering UI lost required behavior: " + pattern)


def verify_documentation() -> None:
    # README is the product overview; build, install and CLI setup guidance
    # lives in docs/ (published later to gh-pages), so check those pages.
    readme = "\n".join(read(name) for name in (
        "docs/build.md", "docs/install.md", "docs/codex-cli-setup.md"))
    markers = [
        "./mvnw -B -ntp clean verify",
        "mvnw.cmd -B -ntp clean verify",
        "releng/jp.updateit.editroom.mcchappy.repository/target/repository/",
        "dist/editroom-mc-chappy-update-site-1.0.0-dev001.zip",
        "dist/editroom-mc-chappy-dropins-1.0.0-dev001.zip",
        "dist/editroom-mc-chappy-zero-network-installer-1.0.0-dev001.zip",
        "install-macos.command",
        "ゼロネットワーク",
        "jp.updateit.editroom.mcchappy.feature.feature.group",
        "Maven 3.9.11",
        "TargetPlatformArtifactResolver",
        "プラグイン管理CLI",
        "0.163.0",
        "Detect and use",
        "Download / Update",
        "自動ダウンロード",
        "既定はプラグイン管理CLI",
    ]
    for marker in markers:
        if marker not in readme:
            fail(f"docs/ is missing required build guidance: {marker}")


def verify_ci() -> None:
    workflow = read(".github/workflows/release_build.yml")
    if "./mvnw -B -ntp clean verify" not in workflow:
        fail("CI must use the pinned Maven wrapper")
    if "mvn -B -ntp clean verify" in workflow.replace("./mvnw -B -ntp clean verify", ""):
        fail("CI contains an unpinned system Maven build")
    for marker in ("dist/*.zip", "dist/*.sha256", "actions/setup-java",
                   "java-version: '21'", "ubuntu-latest", "draft: true",
                   "tools/release-plan.py", "forceContextQualifier", "tools/verify-release-version.py"):
        if marker not in workflow:
            fail(f"Release build workflow is missing {marker}")
    # Release publishing runs on Linux. Native verification is a separate
    # local test path and only a release prerequisite when configured as such.
    if "needs: native-verification" in workflow:
        for marker in ("windows-latest", "macos-15", "actions/setup-python",
                       "actions/setup-node", "@openai/codex@0.163.0",
                       "install-pinned-windows-codex.ps1",
                       "smoke-real-app-server.py --codex codex --expect-version 0.163.0",
                       "./tools/verify-all.sh", "verify-all.ps1", "test-windows-maven-wrapper.ps1",
                       "mvnw.cmd -B -ntp clean verify", "tools/collect-build-output.py",
                       "CodexRealClientControlPlaneTestMain --codex codex",
                       "./tools/generate-protocol-schema.sh", "generate-protocol-schema.ps1",
                       "actions/upload-artifact", "actions/download-artifact"):
            if marker not in workflow:
                fail(f"CI is missing configured multi-OS real-CLI/Tycho verification: {marker}")
        if ("if: matrix.platform == 'windows'" not in workflow
                or "if: matrix.platform == 'posix'" not in workflow):
            fail("CLI install method must be OS-specific, not a broken Windows npm path")
    windows_cli_installer = read("tools/install-pinned-windows-codex.ps1")
    for marker in ("codex-x86_64-pc-windows-msvc.exe", "rust-v$Version",
                   "Get-FileHash", "ExpectedSha256", "GITHUB_PATH", "0.163.0"):
        if marker not in windows_cli_installer:
            fail(f"Windows native Codex installer missing {marker}")
    for relative in ("tools/verify-all.sh", "tools/verify-all.ps1"):
        if "smoke-real-app-server.py" not in read(relative):
            fail(f"{relative} omits the mock transport smoke test")
    if "JsonRpcExpiredQueuedWriteTestMain" not in read("tools/verify-core.sh") \
            or "JsonRpcExpiredQueuedWriteTestMain" not in read("tools/verify-core.ps1") \
            or "CodexRealClientControlPlaneTestMain" not in read("tools/verify-core.sh") \
            or "CodexRealClientControlPlaneTestMain" not in read("tools/verify-core.ps1"):
        fail("Timeout-before-send safety regression must run on all platforms")


def verify_0101_execution_settings() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    service = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java")
    policy = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/ExecutionSettingsPolicy.java")
    smoke = read("standalone/smoke/ExecutionSettingsPolicyTestMain.java")
    reconnect_smoke = read("standalone/smoke/ProjectScopeReconnectTestMain.java")

    for required in (
        "reasoningEffortSelectionInitialized",
        "ExecutionSettingsPolicy.requested(selectedModel(), selectedEffort())",
        "service.resumeThreadSession(existingThread, model, projectScope)",
        "ExecutionSettingsPolicy.afterThreadHandshake",
        "handleModelSelectionChanged()",
        "updateEffortCombo(previousEffort, explicitModelDefault, false)",
    ):
        if required not in view:
            fail(f"0.11.3 execution settings implementation is missing {required}")
    for forbidden in (
        "String effectiveModel = firstNonBlank(session.model(), model)",
        "String effectiveEffort = firstNonBlank(session.reasoningEffort(), effort)",
        "ui(() -> applyThreadSettings(effectiveModel, effectiveEffort))",
    ):
        if forbidden in view:
            fail(f"0.11.3 still allows thread handshake settings to overwrite UI selection: {forbidden}")
    for required in (
        "String threadId, String modelOverride, ProjectScope projectScope",
        "client.resumeThreadSession(",
        "threadId, modelOverride, effectiveProjectScope(projectScope)",
    ):
        if required not in service:
            fail(f"0.11.3 UI service resume override is missing {required}")
    if "service.resumeThreadSession(" not in reconnect_smoke or '"history-model"' not in reconnect_smoke:
        fail("0.11.3 UI service resume override regression test is missing")

    for required in (
        "return requested;",
        "explicitModelDefault",
        "containsIgnoreCase",
        "allowUnknownHistoricalEffort",
    ):
        if required not in policy:
            fail(f"0.11.3 execution settings policy is missing {required}")
    for required in (
        "thread handshake replaced the user-selected model",
        "explicit model-default effort must remain Default",
        "unsupported effort must fall back to the selected model default",
    ):
        if required not in smoke:
            fail(f"0.11.3 execution settings regression test is missing {required}")

    preferences = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java")
    initializer = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferenceInitializer.java")
    preference_page = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java")
    for required in (
        'FAST_MODE_ENABLED = "codex.fastMode.enabled"',
        'defaults.putBoolean(PreferenceConstants.FAST_MODE_ENABLED, false)',
        'fastModeEnabled = new Button(general, SWT.CHECK)',
        'store.setValue(PreferenceConstants.FAST_MODE_ENABLED, fastModeEnabled.getSelection())',
    ):
        if required not in preferences + initializer + preference_page:
            fail(f"0.11.3 Fast mode preference regression is missing {required}")
    for required in (
        'fastModeButton = new Button(composerSettings, SWT.CHECK)',
        'setFastModeEnabled(fastModeButton.getSelection(), true, true)',
        'serviceTierOverride = enabled ? "priority" : null',
        'setFastModeEnabled(true, true, true)',
        'setFastModeEnabled(false, true, true)',
    ):
        if required not in view:
            fail(f"0.11.3 Fast mode View regression is missing {required}")
    if 'serviceTierOverride = "default"' in view:
        fail("Fast mode OFF must preserve the UI-null state rather than persisting a sticky tier")
    core = read("plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexAppServerClient.java")
    for required in ('"serviceTierForTurn"', '"priority".equals(serviceTier) ? "priority" : "default"',
                     'startTurnWithTierCompatibility', 'isUnsupportedParameter',
                     'java.util.Collections.reverse(chronologicalItems)'):
        if required not in core:
            fail(f"0.15.6 per-turn Fast / paged history compatibility missing {required}")


def verify_0113_history_scope() -> None:
    view = read("plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexView.java")
    start = view.index("    private void openHistoryThread(String requestedThreadId) {")
    end = view.index("\n    void openRun(", start)
    method = view[start:end]
    if "service.readThreadWindow(requestedThreadId)" not in method:
        fail("history must use a read-only thread operation")
    if "resumeThreadSession(" in method:
        fail("history navigation must never resume a thread")
    if not (ROOT / "tools/verify-history-thread-compile.py").is_file():
        fail("0.11.3 isolated semantic compilation verifier is missing")


JAVA_NON_CODE = re.compile(
    r'/\*.*?\*/|//[^\r\n]*|"""(?:\\.|(?!""")[\s\S])*"""|"(?:\\.|[^"\\])*"|'
    r"'(?:\\.|[^'\\])*'", re.DOTALL
)
JAVA_PACKAGE = re.compile(r"\bpackage\s+([\w$]+(?:\s*\.\s*[\w$]+)*)\s*;")


def verify_java_namespace(root: Path = ROOT) -> None:
    prefix = "jp.updateit.editroom.mcchappy"
    src_roots = sorted((root / "plugins").glob("*/src"))
    product_sources = [(path, module_src) for module_src in src_roots for path in module_src.rglob("*.java")]
    if not product_sources:
        fail("No plug-in Java sources found")
    development_sources = [
        (path, None)
        for ext in ("*.java", "*.java.in")
        for path in (root / "standalone").rglob(ext)
    ]
    for source, source_root in product_sources + development_sources:
        if source.name in ("module-info.java", "module-info.java.in"):
            continue
        clean = JAVA_NON_CODE.sub(" ", source.read_text(encoding="utf-8-sig"))
        declared = JAVA_PACKAGE.search(clean)
        if not declared and source_root is None:
            # The standalone harnesses also contain unnamed main-class fixtures.
            continue
        package = re.sub(r"\s+", "", declared[1]) if declared else ""
        expected = ".".join(source.relative_to(source_root).parts[:-1]) if source_root else package
        if package != expected or not (package == prefix or package.startswith(prefix + ".")):
            fail(f"{source.relative_to(root)}: use {prefix}.* and match the declared package to its source path")


def main() -> int:
    verify_java_namespace()
    if sys.argv[1:] == ["--java-namespace-only"]:
        print("JAVA PACKAGE NAMING VALIDATION PASSED")
        return 0
    verify_parent_pom()
    verify_child_poms()
    verify_target_definition()
    verify_feature_installability()
    verify_versions()
    verify_pde_build_properties()
    verify_manifest_dependencies()
    verify_runtime_management()
    verify_nullable_protocol_payloads()
    verify_history_and_ui_threading()
    verify_plan_mode_and_conversation_ui()
    verify_preferences_layout_and_eclipse_tools()
    verify_055_interaction_and_context_mode()
    verify_077_context_mode_disabled_by_default()
    verify_078_latest_managed_runtime()
    verify_083_transcript_and_inline_input()
    verify_082_swt_threading_boundary()
    verify_060_changed_file_review()
    verify_061_weekly_rate_limit()
    verify_062_slash_commands()
    verify_064_eclipse_tool_reliability()
    verify_066_windows_login_and_release_notes()
    verify_067_context_mode_runner_validation()
    verify_068_windows_context_mode_argument_isolation()
    verify_069_turn_latency_and_hidden_new_thread()
    verify_0610_history_default_and_tool_bootstrap()
    verify_070_language_tooltip_and_plan_handoff()
    verify_071_connection_and_collapsed_activity()
    verify_072_request_input_and_default_mode()
    verify_074_history_resume_and_model_restore()
    verify_075_transcript_file_links()
    verify_090_workspace_file_open_policy()
    verify_087_filesystem_access_policy()
    verify_zero_network_installer_sources()
    verify_wrapper()
    verify_turn_chronology()
    verify_active_steer_ui()
    verify_documentation()
    verify_0101_execution_settings()
    verify_0113_history_scope()
    verify_ci()
    provider_source = (ROOT / "plugins/jp.updateit.editroom.mcchappy.tools.eclipse/src/jp/updateit/editroom/mcchappy/tools/eclipse/JdtEclipseToolProvider.java").read_text(encoding="utf-8")
    if "catch (InterruptedException" in provider_source:
        fail("JdtEclipseToolProvider must not catch InterruptedException unless an invoked API declares it")

    print("BUILD LAYOUT VALIDATION PASSED")
    print(f"Maven: {MAVEN_VERSION}")
    print(f"Tycho: {TYCHO_VERSION}")
    print(f"Project: {VERSION}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (AssertionError, ET.ParseError) as error:
        print(f"BUILD LAYOUT VALIDATION FAILED: {error}", file=sys.stderr)
        raise SystemExit(1)
