#!/usr/bin/env python3
from __future__ import annotations

import hashlib
import io
import sys
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]

CONTENT_INDEXES = {"content.jar", "content.xml", "content.xml.xz"}
ARTIFACT_INDEXES = {"artifacts.jar", "artifacts.xml", "artifacts.xml.xz"}
LEGAL_FILES = ("LICENSE", "NOTICE", "THIRD_PARTY_NOTICES.md", "THIRD_PARTY_NOTICES_ja.md",
               "LICENSES/Apache-2.0.txt")
FONT_BUNDLE = "jp.updateit.editroom.mcchappy.fonts"
FONT_FEATURE = FONT_BUNDLE + ".feature"
FONT_FEATURE_IU = FONT_FEATURE + ".feature.group"
MAIN_FEATURE = "jp.updateit.editroom.mcchappy.feature"
MAIN_FEATURE_IU = MAIN_FEATURE + ".feature.group"
FONT_CAPABILITY = "jp.updateit.editroom.mcchappy.transcript.fonts"
FONT_ASSETS = ("fonts/transcript-regular.woff2", "fonts/transcript-bold.woff2", "fonts/NOTICES.txt")
UI_ASSETS = ("webview/transcript.html", "webview/transcript.css", "webview/transcript.js",
             "icons/codex-view.svg")
OWN_BUNDLES = (
    "jp.updateit.editroom.mcchappy.core",
    "jp.updateit.editroom.mcchappy.ui",
    "jp.updateit.editroom.mcchappy.tools.eclipse",
    "jp.updateit.editroom.mcchappy.svn.cli",
    FONT_BUNDLE,
)


def fail(message: str) -> None:
    raise AssertionError(message)


def built_archive(kind: str, directory: Path = ROOT / "dist") -> Path:
    """Find the one archive a clean build leaves behind, whatever its release label."""
    matches = sorted(directory.glob(f"editroom-mc-chappy-{kind}-[0-9]*.zip"))
    if len(matches) != 1:
        fail(f"expected exactly one {kind} archive in {directory}, found {[p.name for p in matches]}")
    return matches[0]


def assert_release_legal_files(archive: zipfile.ZipFile, prefix: str = "") -> None:
    for relative in LEGAL_FILES:
        entry = prefix + relative
        if archive.namelist().count(entry) != 1:
            fail(f"expected one license/notice entry: {entry}")
        if archive.read(entry) != (ROOT / relative).read_bytes():
            fail(f"release license/notice differs from source: {entry}")


def assert_feature_license(license_node: ET.Element | None, location: str) -> None:
    language = "" if license_node is None else (license_node.text or "")
    mit = " ".join((ROOT / "LICENSE").read_text(encoding="utf-8").split())
    if mit not in " ".join(language.split()):
        fail(f"{location} does not include the project MIT license")
    if "Apache-2.0" not in language:
        fail(f"{location} does not identify the Codex protocol's separate terms")


def read_metadata_from_jar(archive: zipfile.ZipFile, entry: str, xml_name: str) -> str:
    with zipfile.ZipFile(io.BytesIO(archive.read(entry))) as nested:
        return nested.read(xml_name).decode("utf-8", errors="replace")


def content_xml(archive: zipfile.ZipFile, names: set[str]) -> str | None:
    if "content.jar" in names:
        return read_metadata_from_jar(archive, "content.jar", "content.xml")
    if "content.xml" in names:
        return archive.read("content.xml").decode("utf-8", errors="replace")
    return None


def assert_no_remote_repository_references(metadata: str) -> None:
    root = ET.fromstring(metadata)
    references = root.find("references")
    if references is None:
        return
    remote = []
    for reference in references.findall("repository"):
        location = reference.attrib.get("location", "")
        if location.startswith(("http://", "https://")):
            remote.append(location)
    if remote:
        fail("p2 archive contains remote repository references: " + ", ".join(sorted(set(remote))))


def nested_jar_entries(archive: zipfile.ZipFile, entry: str) -> tuple[set[str], dict[str, bytes]]:
    with zipfile.ZipFile(io.BytesIO(archive.read(entry))) as nested:
        # Tycho JARs include directory entries such as META-INF/. Preserve the
        # exact file names and exclude directories before reading payloads; a
        # stripped directory name is not an entry that ZipFile can read.
        payloads = {
            info.filename: nested.read(info)
            for info in nested.infolist() if info.filename and not info.is_dir()
        }
    return set(payloads), payloads


def assert_bundle_contents(archive: zipfile.ZipFile, entry: str, required: tuple[str, ...]) -> dict[str, bytes]:
    names, payloads = nested_jar_entries(archive, entry)
    missing = [name for name in required if name not in names]
    if missing:
        fail(f"bundle {entry} is missing required entries: " + ", ".join(missing))
    if entry.startswith("plugins/"):
        assert_plugin_payload(entry, payloads)
    return payloads


def assert_plugin_payload(entry: str, payloads: dict[str, bytes]) -> None:
    for relative in LEGAL_FILES:
        if payloads.get(f"META-INF/{relative}") != (ROOT / relative).read_bytes():
            fail(f"bundle {entry} is missing or has stale license/notice: {relative}")
    if Path(entry).name.startswith("jp.updateit.editroom.mcchappy.ui_"):
        for name in UI_ASSETS:
            expected = (ROOT / "plugins/jp.updateit.editroom.mcchappy.ui" / name).read_bytes()
            if not expected.strip() or payloads.get(name) != expected:
                fail(f"bundle {entry} is missing or has stale UI resource: {name}")
        if any(name.startswith("fonts/") for name in payloads):
            fail(f"base UI bundle {entry} contains fonts; install the optional font bundle instead")
    if Path(entry).name.startswith(FONT_BUNDLE + "_"):
        for name in FONT_ASSETS:
            expected = (ROOT / "plugins" / FONT_BUNDLE / name).read_bytes()
            if not expected.strip() or payloads.get(name) != expected:
                fail(f"bundle {entry} is missing or has stale font resource: {name}")


def assert_nested_bundle(archive: zipfile.ZipFile, entry: str) -> None:
    _, payloads = nested_jar_entries(archive, entry)
    assert_plugin_payload(entry, payloads)


def find_bundle(names: set[str], bundle_id: str) -> list[str]:
    prefix = f"plugins/{bundle_id}_"
    return sorted(name for name in names if name.startswith(prefix) and name.endswith(".jar"))


def unfold_manifest(payload: bytes) -> str:
    # JAR manifests wrap long fields with a newline followed by one space.
    # Unfold before decoding because the wrap may split a UTF-8 sequence.
    return (payload.replace(b"\r\n", b"\n").replace(b"\r", b"\n")
            .replace(b"\n ", b"").decode("utf-8", errors="replace"))


def validate_feature_jars(archive: zipfile.ZipFile, names: set[str], prefix: str = "") -> None:
    features = {
        name for name in names if name.startswith(prefix + "features/") and name.endswith(".jar")
    }
    for feature_id in (MAIN_FEATURE, FONT_FEATURE):
        found = sorted(name for name in features if name.startswith(prefix + f"features/{feature_id}_"))
        if len(found) != 1:
            fail(f"expected one {feature_id} feature JAR, found {len(found)}")
        feature = assert_bundle_contents(archive, found[0], ("feature.xml",))
        node = ET.fromstring(feature["feature.xml"])
        if feature_id == MAIN_FEATURE:
            assert_feature_license(node.find("license"), "p2 feature license")
            if any(plugin.get("id") == FONT_BUNDLE for plugin in node.findall("plugin")):
                fail("base feature includes the optional font bundle")
        else:
            if [plugin.get("id") for plugin in node.findall("plugin")] != [FONT_BUNDLE]:
                fail("font feature must contain only the font bundle")
            if "SIL Open Font License 1.1" not in node.findtext("license", ""):
                fail("font feature does not identify the font license")
    if len(features) != 2:
        fail(f"expected two Codex feature JARs, found {len(features)}")


def validate_font_metadata(metadata: str) -> None:
    units = {unit.get("id"): unit for unit in ET.fromstring(metadata).findall("./units/unit")}
    base = units.get(MAIN_FEATURE_IU)
    font = units.get(FONT_FEATURE_IU)
    if base is None or font is None or FONT_BUNDLE not in units or "jp.updateit.editroom.mcchappy.ui" not in units:
        fail("Codex or optional font IU is missing from content metadata")
    assert_feature_license(base.find("licenses/license"), "p2 install metadata")
    if "SIL Open Font License 1.1" not in font.findtext("licenses/license", ""):
        fail("p2 font install metadata does not identify the font license")
    def requirements(iu: ET.Element) -> set[str]:
        return {rq.get("name", rq.get("namespace")) for rq in iu.findall("requires/*")}
    for base_id in (MAIN_FEATURE_IU, "jp.updateit.editroom.mcchappy.ui"):
        if requirements(units[base_id]) & {FONT_FEATURE_IU, FONT_BUNDLE, FONT_CAPABILITY}:
            fail("base p2 install unexpectedly depends on the optional font")
    base_req = font.find(f"requires/required[@name='{MAIN_FEATURE_IU}']")
    if (base_req is None or base_req.get("greedy") != "false" or base_req.get("optional") == "true"
            or base_req.find("filter") is not None or FONT_BUNDLE not in requirements(font)):
        fail("font p2 feature must require the explicitly installed base feature and the font bundle")
    if FONT_CAPABILITY not in requirements(units[FONT_BUNDLE]):
        fail("font p2 bundle must require the compatible UI capability")
    if not any(cap.get("namespace") == FONT_CAPABILITY
               for cap in units["jp.updateit.editroom.mcchappy.ui"].findall("provides/provided")):
        fail("base p2 UI must advertise its compatible font capability")


def validate(path: Path) -> None:
    if not path.is_file():
        fail(f"p2 archive not found: {path}")

    with zipfile.ZipFile(path) as archive:
        names = {name.rstrip("/") for name in archive.namelist() if name}
        if not (CONTENT_INDEXES & names):
            fail("content metadata is missing at the ZIP root")
        if not (ARTIFACT_INDEXES & names):
            fail("artifact metadata is missing at the ZIP root")

        validate_feature_jars(archive, names)

        bundle_entries: dict[str, str] = {}
        for bundle_id in OWN_BUNDLES:
            found = find_bundle(names, bundle_id)
            if len(found) != 1:
                fail(f"expected one {bundle_id} bundle, found {len(found)}")
            bundle_entries[bundle_id] = found[0]

        foreign = sorted(
            name for name in names
            if name.startswith("plugins/") and name.endswith(".jar")
            and not any(name.startswith(f"plugins/{bundle_id}_") for bundle_id in OWN_BUNDLES)
        )
        if foreign:
            fail(
                "thin update site contains foreign/platform bundles; this causes needless provisioning: "
                + ", ".join(foreign[:10])
            )

        assert_release_legal_files(archive)
        assert_nested_bundle(archive, bundle_entries[FONT_BUNDLE])
        assert_bundle_contents(
            archive,
            bundle_entries["jp.updateit.editroom.mcchappy.core"],
            (
                "META-INF/MANIFEST.MF",
                "jp/updateit/editroom/mcchappy/core/CodexAppServerClient.class",
                "jp/updateit/editroom/mcchappy/core/DynamicToolProvider.class",
                "jp/updateit/editroom/mcchappy/core/svn/SvnCliInstaller.class",
            ),
        )
        ui_payloads = assert_bundle_contents(
            archive,
            bundle_entries["jp.updateit.editroom.mcchappy.ui"],
            (
                "META-INF/MANIFEST.MF",
                "plugin.xml",
                "jp/updateit/editroom/mcchappy/ui/CodexPlugin.class",
                "jp/updateit/editroom/mcchappy/ui/CodexView.class",
                "jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.class",
                "jp/updateit/editroom/mcchappy/ui/EclipseToolSupport.class",
            ),
        )
        tools_payloads = assert_bundle_contents(
            archive,
            bundle_entries["jp.updateit.editroom.mcchappy.tools.eclipse"],
            (
                "META-INF/MANIFEST.MF",
                "jp/updateit/editroom/mcchappy/tools/eclipse/ToolsPlugin.class",
                "jp/updateit/editroom/mcchappy/tools/eclipse/JdtEclipseToolProvider.class",
            ),
        )

        assert_bundle_contents(archive, bundle_entries["jp.updateit.editroom.mcchappy.svn.cli"], (
            "META-INF/MANIFEST.MF",
            "jp/updateit/editroom/mcchappy/svn/cli/SvnCliPlugin.class",
            "jp/updateit/editroom/mcchappy/svn/cli/SvnCliBackend.class",
            "jp/updateit/editroom/mcchappy/svn/cli/SubclipseBackend.class",
        ))

        plugin_xml = ui_payloads["plugin.xml"].decode("utf-8", errors="replace")
        for marker in (
            'point="org.eclipse.ui.views"',
            'point="org.eclipse.ui.preferencePages"',
            'point="org.eclipse.core.runtime.preferences"',
        ):
            if marker not in plugin_xml:
                fail(f"UI bundle plugin.xml is missing extension declaration: {marker}")

        ui_manifest = unfold_manifest(ui_payloads["META-INF/MANIFEST.MF"])
        if "org.eclipse.jdt.core" in ui_manifest:
            fail("base UI bundle must not require JDT; Java tools belong in the optional tools bundle")
        tools_manifest = unfold_manifest(tools_payloads["META-INF/MANIFEST.MF"])
        for marker in (
            "org.eclipse.jdt.core;resolution:=optional",
            "org.eclipse.jdt.core.manipulation;resolution:=optional",
        ):
            if marker not in tools_manifest:
                fail(f"tools bundle must declare optional JDT dependency: {marker}")

        metadata = content_xml(archive, names)
        if metadata is None:
            fail("content.jar or content.xml is required for validation")
        validate_font_metadata(metadata)
        assert_no_remote_repository_references(metadata)

    print("MINIMAL LOCAL P2 ARCHIVE VALIDATION PASSED")
    print(f"Archive: {path}")
    print("Installable IU: jp.updateit.editroom.mcchappy.feature.feature.group")
    print(f"Optional installable IU: {FONT_FEATURE_IU}")
    print("Bundled plug-ins: 5 (Codex only; font optional in p2)")
    print("Bundled Eclipse platform plug-ins: 0")
    print("Remote p2 repository references: 0")


def validate_dropins(path: Path) -> None:
    if not path.is_file():
        fail(f"dropins archive not found: {path}")
    with zipfile.ZipFile(path) as archive:
        names = {name.rstrip("/") for name in archive.namelist() if name}
        validate_feature_jars(archive, names, "mc-chappy/eclipse/")
        for bundle_id in OWN_BUNDLES:
            prefix = f"mc-chappy/eclipse/plugins/{bundle_id}_"
            found = [name for name in names if name.startswith(prefix) and name.endswith(".jar")]
            if len(found) != 1:
                fail(f"dropins archive must contain one {bundle_id} bundle")
            assert_nested_bundle(archive, found[0])
        foreign = [
            name for name in names
            if name.startswith("mc-chappy/eclipse/plugins/") and name.endswith(".jar")
            and not any(name.startswith(f"mc-chappy/eclipse/plugins/{bundle_id}_") for bundle_id in OWN_BUNDLES)
        ]
        if foreign:
            fail("dropins archive contains foreign bundles")
        assert_release_legal_files(archive, "mc-chappy/")
    print("MINIMAL DROPINS ARCHIVE VALIDATION PASSED")
    print(f"Archive: {path}")



def validate_zero_network_installer(path: Path) -> None:
    if not path.is_file():
        fail(f"zero-network installer not found: {path}")
    with zipfile.ZipFile(path) as archive:
        names = {name.rstrip("/") for name in archive.namelist() if name}
        roots = sorted({name.split("/", 1)[0] for name in names if "/" in name})
        if len(roots) != 1:
            fail(f"zero-network installer must have one root directory, found: {roots}")
        root = roots[0]
        assert_release_legal_files(archive, f"{root}/")
        assert_release_legal_files(archive, f"{root}/payload/mc-chappy/")
        required_scripts = (
            "README.txt",
            "install-payload.sh",
            "install-macos.command",
            "uninstall-macos.command",
            "install-linux.sh",
            "uninstall-linux.sh",
            "install-windows.ps1",
            "uninstall-windows.ps1",
        )
        for relative in required_scripts:
            entry = f"{root}/{relative}"
            if entry not in names:
                fail(f"zero-network installer is missing {relative}")

        prefix = f"{root}/payload/mc-chappy/"
        for entry in archive.infolist():
            if not entry.filename.startswith(prefix) or entry.is_dir():
                continue
            relative = entry.filename[len(prefix):]
            sidecar = f"{root}/checksums/{relative}.sha256"
            if archive.namelist().count(sidecar) != 1:
                fail(f"zero-network installer is missing a unique checksum: {relative}")
            expected = hashlib.sha256(archive.read(entry)).hexdigest()
            if archive.read(sidecar).strip() != expected.encode("ascii"):
                fail(f"zero-network installer has incorrect checksum: {relative}")

        validate_feature_jars(archive, names, f"{root}/payload/mc-chappy/eclipse/")
        for bundle_id in OWN_BUNDLES:
            prefix = f"{root}/payload/mc-chappy/eclipse/plugins/{bundle_id}_"
            found = [name for name in names if name.startswith(prefix) and name.endswith(".jar")]
            if len(found) != 1:
                fail(f"zero-network installer must contain one {bundle_id} bundle")
            assert_nested_bundle(archive, found[0])

        forbidden_entries = [
            name for name in names
            if name.endswith(("content.jar", "content.xml", "content.xml.xz", "artifacts.jar", "artifacts.xml", "artifacts.xml.xz"))
        ]
        if forbidden_entries:
            fail("zero-network installer must not contain p2 repository metadata")

        for relative in required_scripts:
            payload = archive.read(f"{root}/{relative}").decode("utf-8", errors="replace")
            lower = payload.lower()
            for forbidden in (
                "http://",
                "https://",
                "curl ",
                "wget ",
                "invoke-webrequest",
                "org.eclipse.equinox.p2.director",
                "install new software",
            ):
                if forbidden in lower:
                    fail(f"zero-network script {relative} contains network/p2 operation: {forbidden}")
        install_payload = "\n".join(
            archive.read(f"{root}/{name}").decode("utf-8", errors="replace")
            for name in ("install-macos.command", "install-linux.sh", "install-windows.ps1")
        )
        if "dropins" not in install_payload or "payload/mc-chappy" not in install_payload.replace("\\", "/"):
            fail("zero-network installers must copy the bundled payload into dropins")
    print("ZERO-NETWORK INSTALLER VALIDATION PASSED")
    print(f"Archive: {path}")
    print("Network operations: 0")
    print("p2 operations: 0")

def main() -> int:
    path = Path(sys.argv[1]).expanduser().resolve() if len(sys.argv) > 1 else built_archive("update-site")
    validate(path)
    if len(sys.argv) > 2:
        validate_dropins(Path(sys.argv[2]).expanduser().resolve())
    if len(sys.argv) > 3:
        validate_zero_network_installer(Path(sys.argv[3]).expanduser().resolve())
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (AssertionError, ET.ParseError, OSError, KeyError, zipfile.BadZipFile) as error:
        print(f"P2 ARCHIVE VALIDATION FAILED: {error}", file=sys.stderr)
        raise SystemExit(1)
