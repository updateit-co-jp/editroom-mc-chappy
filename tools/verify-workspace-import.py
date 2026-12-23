#!/usr/bin/env python3
from __future__ import annotations

import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

EXPECTED_PROJECTS = {
    "plugins/jp.updateit.editroom.mcchappy.core": ("jp.updateit.editroom.mcchappy.core", "java-plugin"),
    "plugins/jp.updateit.editroom.mcchappy.ui": ("jp.updateit.editroom.mcchappy.ui", "java-plugin"),
    "plugins/jp.updateit.editroom.mcchappy.tools.eclipse": ("jp.updateit.editroom.mcchappy.tools.eclipse", "java-plugin"),
    "plugins/jp.updateit.editroom.mcchappy.fonts": ("jp.updateit.editroom.mcchappy.fonts", "resource-plugin"),
    "features/jp.updateit.editroom.mcchappy.fonts.feature": ("jp.updateit.editroom.mcchappy.fonts.feature", "plain"),
    "features/jp.updateit.editroom.mcchappy.feature": ("jp.updateit.editroom.mcchappy.feature", "plain"),
    "releng/jp.updateit.editroom.mcchappy.target": ("jp.updateit.editroom.mcchappy.target", "plain"),
    "releng/jp.updateit.editroom.mcchappy.repository": ("jp.updateit.editroom.mcchappy.repository", "plain"),
    "standalone": ("jp.updateit.editroom.mcchappy.dev", "plain"),
}


def fail(message: str) -> None:
    raise AssertionError(message)


def text(node: ET.Element | None) -> str:
    return "" if node is None or node.text is None else node.text.strip()


def verify_project(relative: str, expected_name: str, kind: str) -> None:
    base = ROOT / relative
    project_file = base / ".project"
    if not project_file.is_file():
        fail(f"missing {project_file.relative_to(ROOT)}")
    project = ET.parse(project_file).getroot()
    actual_name = text(project.find("name"))
    if actual_name != expected_name:
        fail(f"{relative}/.project name={actual_name!r}, expected {expected_name!r}")

    natures = {text(node) for node in project.findall("./natures/nature")}
    builders = {text(node) for node in project.findall("./buildSpec/buildCommand/name")}
    if kind in {"java-plugin", "fragment", "resource-plugin"}:
        if "org.eclipse.pde.PluginNature" not in natures:
            fail(f"{relative} is missing org.eclipse.pde.PluginNature")
        required_pde_builders = {"org.eclipse.pde.ManifestBuilder", "org.eclipse.pde.SchemaBuilder"}
        if not required_pde_builders.issubset(builders):
            fail(f"{relative} missing PDE builders: {required_pde_builders - builders}")
    if kind == "java-plugin":
        if "org.eclipse.jdt.core.javanature" not in natures:
            fail(f"{relative} is missing Java nature")
        if "org.eclipse.jdt.core.javabuilder" not in builders:
            fail(f"{relative} is missing Java builder")
        verify_classpath(base)
        verify_java_settings(base)


def verify_classpath(base: Path) -> None:
    cp_file = base / ".classpath"
    if not cp_file.is_file():
        fail(f"missing {cp_file.relative_to(ROOT)}")
    cp = ET.parse(cp_file).getroot()
    entries = {(entry.get("kind"), entry.get("path")) for entry in cp.findall("classpathentry")}
    required = {
        ("src", "src"),
        ("con", "org.eclipse.pde.core.requiredPlugins"),
        (
            "con",
            "org.eclipse.jdt.launching.JRE_CONTAINER/"
            "org.eclipse.jdt.internal.debug.ui.launcher.StandardVMType/JavaSE-21",
        ),
        ("output", "bin"),
    }
    if not required.issubset(entries):
        fail(f"{base.relative_to(ROOT)}/.classpath missing entries: {required - entries}")


def verify_java_settings(base: Path) -> None:
    prefs = base / ".settings/org.eclipse.jdt.core.prefs"
    if not prefs.is_file():
        fail(f"missing {prefs.relative_to(ROOT)}")
    values = {}
    for line in prefs.read_text(encoding="utf-8").splitlines():
        if "=" in line:
            key, value = line.split("=", 1)
            values[key] = value
    for key in (
        "org.eclipse.jdt.core.compiler.codegen.targetPlatform",
        "org.eclipse.jdt.core.compiler.compliance",
        "org.eclipse.jdt.core.compiler.source",
    ):
        if values.get(key) != "21":
            fail(f"{prefs.relative_to(ROOT)} {key} must be 21")


def verify_versions() -> None:
    files = {
        "pom.xml": "1.0.0-SNAPSHOT",
        "plugins/jp.updateit.editroom.mcchappy.core/META-INF/MANIFEST.MF": "Bundle-Version: 1.0.0.qualifier",
        "plugins/jp.updateit.editroom.mcchappy.ui/META-INF/MANIFEST.MF": "Bundle-Version: 1.0.0.qualifier",
        "plugins/jp.updateit.editroom.mcchappy.tools.eclipse/META-INF/MANIFEST.MF": "Bundle-Version: 1.0.0.qualifier",
        "features/jp.updateit.editroom.mcchappy.feature/feature.xml": 'version="1.0.0.qualifier"',
        "releng/jp.updateit.editroom.mcchappy.repository/category.xml": '<feature id="jp.updateit.editroom.mcchappy.feature">',
    }
    for relative, expected in files.items():
        content = (ROOT / relative).read_text(encoding="utf-8")
        if expected not in content:
            fail(f"{relative} does not contain {expected!r}")


def verify_target() -> None:
    target = (ROOT / "releng/jp.updateit.editroom.mcchappy.target/jp.updateit.editroom.mcchappy.target.target").read_text(
        encoding="utf-8"
    )
    if "https://download.eclipse.org/releases/2025-06" not in target:
        fail("target definition is not based on Eclipse 2025-06")
    feature = (ROOT / "features/jp.updateit.editroom.mcchappy.feature/feature.xml").read_text(encoding="utf-8")
    if "<requires>" in feature or 'feature="org.eclipse.platform"' in feature:
        fail("feature must not require org.eclipse.platform; bundle requirements provide RCP portability")


def verify_launches() -> None:
    launch_dir = ROOT / "standalone/launch"
    launches = sorted(launch_dir.glob("*.launch"))
    if len(launches) < 3:
        fail("expected Windows, Unix, and real Codex shared launch configurations")
    for launch in launches:
        root = ET.parse(launch).getroot()
        if root.tag != "launchConfiguration":
            fail(f"invalid launch root in {launch.relative_to(ROOT)}")
        if root.get("type") != "org.eclipse.pde.ui.RuntimeWorkbench":
            fail(f"invalid launch type in {launch.relative_to(ROOT)}")
        attributes = {node.get("key"): node.get("value") for node in root}
        if attributes.get("application") != "org.eclipse.ui.ide.workbench":
            fail(f"missing platform application in {launch.relative_to(ROOT)}")
        if attributes.get("default") != "true":
            fail(f"launch must include all workspace and enabled target plug-ins: {launch.relative_to(ROOT)}")
    windows = (launch_dir / "Codex Mock Platform - Windows.launch").read_text(encoding="utf-8")
    unix = (launch_dir / "Codex Mock Platform - Linux-macOS.launch").read_text(encoding="utf-8")
    if "jp.updateit.editroom.mcchappy.executable" not in windows or "mock-codex.cmd" not in windows:
        fail("Windows mock launch does not configure mock-codex.cmd")
    if "jp.updateit.editroom.mcchappy.executable" not in unix or "mock-codex.sh" not in unix:
        fail("Unix mock launch does not configure mock-codex.sh")


def verify_runtime_resolution() -> None:
    constants = (ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/PreferenceConstants.java").read_text(
        encoding="utf-8"
    )
    service = (ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexUiService.java").read_text(
        encoding="utf-8"
    )
    resolver = (ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexExecutableResolver.java").read_text(
        encoding="utf-8"
    )
    for value in ("jp.updateit.editroom.mcchappy.executable", "CODEX_EXECUTABLE"):
        if value not in constants:
            fail(f"missing runtime executable override {value}")
    for marker in ("CodexExecutableResolver", "standaloneAppServer()", "CodexPlugin.pluginVersion()"):
        if marker not in service:
            fail(f"CodexUiService runtime integration is missing {marker}")
    preference = (ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.java").read_text(
        encoding="utf-8"
    )
    installer = (ROOT / "plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/CodexReleaseInstaller.java").read_text(
        encoding="utf-8"
    )
    for marker in ("RUNTIME_MODE_EXISTING", "RUNTIME_MODE_MANAGED", "MANAGED_VERSION"):
        if marker not in constants:
            fail(f"missing runtime selection preference {marker}")
    for marker in ("/opt/homebrew/bin/codex", "resolveManaged", "managedInstaller"):
        if marker not in resolver:
            fail(f"Codex executable resolver is missing {marker}")
    messages = (ROOT / "plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/messages.properties").read_text(
        encoding="utf-8"
    )
    for marker in ("preference.detectAndUse", "preference.downloadUpdate", "preference.removeVersion", "preference.testManaged"):
        if marker not in preference or marker + "=" not in messages:
            fail(f"Codex preference page is missing localized control {marker}")
    for marker in ("api.github.com", "sha256:", "codex-aarch64-apple-darwin.tar.gz"):
        if marker not in installer:
            fail(f"managed Codex installer is missing {marker}")


def main() -> int:
    for relative, (name, kind) in EXPECTED_PROJECTS.items():
        verify_project(relative, name, kind)
    verify_versions()
    verify_target()
    verify_launches()
    verify_runtime_resolution()
    print("WORKSPACE IMPORT VALIDATION PASSED")
    print("Projects:")
    for relative, (name, _) in EXPECTED_PROJECTS.items():
        print(f"- {name}: {relative}")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (AssertionError, ET.ParseError) as error:
        print(f"WORKSPACE IMPORT VALIDATION FAILED: {error}", file=sys.stderr)
        raise SystemExit(1)
