#!/usr/bin/env python3
from __future__ import annotations

import hashlib
import io
import tempfile
import xml.etree.ElementTree as ET
import zipfile
from pathlib import Path

from validate_p2_archive import (
    FONT_ASSETS, FONT_BUNDLE, FONT_CAPABILITY, FONT_FEATURE, FONT_FEATURE_IU, LEGAL_FILES,
    MAIN_FEATURE, MAIN_FEATURE_IU, OWN_BUNDLES, ROOT, UI_ASSETS, validate, validate_dropins,
    validate_zero_network_installer,
)


def nested_xml(name: str, content: str) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        archive.writestr(name, content)
    return buffer.getvalue()


def nested_jar(entries: dict[str, bytes | str]) -> bytes:
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w", zipfile.ZIP_DEFLATED) as archive:
        # Real Tycho feature and plug-in JARs contain explicit directory
        # entries. Keep those in fixtures to catch directory-as-file reads.
        directories = {"META-INF/"}
        for name in entries:
            directories.update(str(parent) + "/" for parent in Path(name).parents
                               if str(parent) != ".")
        for directory in sorted(directories):
            archive.writestr(directory, b"")
        for name, content in entries.items():
            archive.writestr(name, content)
    return buffer.getvalue()


def licensed_bundle(entries: dict[str, bytes | str], *, omit: str = "") -> bytes:
    legal = {f"META-INF/{relative}": (ROOT / relative).read_bytes()
             for relative in LEGAL_FILES if relative != omit}
    return nested_jar(entries | legal)


def add_legal_files(archive: zipfile.ZipFile, prefix: str = "", *, omit: str = "") -> None:
    for relative in LEGAL_FILES:
        if relative != omit:
            archive.writestr(prefix + relative, (ROOT / relative).read_bytes())


def ui_assets(omit: str) -> dict[str, bytes]:
    return {name: (ROOT / "plugins/jp.updateit.editroom.mcchappy.ui" / name).read_bytes()
            for name in UI_ASSETS if name != omit}


def create_archive(path: Path, *, foreign_bundle: bool = False, omit_legal: str = "",
                   missing_feature_license: bool = False, omit_bundle_notice: bool = False,
                   missing_install_license: bool = False, omit_asset: str = "",
                   main_requires_font: bool = False, font_requires_ui: bool = True,
                   font_pulls_base: bool = False) -> None:
    content = (
        '<?xml version="1.0" encoding="UTF-8"?>'
        '<repository name="test" type="metadata" version="1">'
        '<properties size="0"/><units size="1">'
        '<unit id="jp.updateit.editroom.mcchappy.feature.feature.group" version="1.0.0.dev001"/>'
        '</units></repository>'
    )
    metadata = ET.fromstring(content)
    feature_path = ROOT / "features/jp.updateit.editroom.mcchappy.feature/feature.xml"
    if not missing_install_license:
        unit = metadata.find("./units/unit")
        licenses = ET.SubElement(unit, "licenses", size="1")
        licenses.append(ET.parse(feature_path).getroot().find("license"))
    units = metadata.find("units")
    if main_requires_font:
        requirements = ET.SubElement(units.find("unit"), "requires")
        ET.SubElement(requirements, "required", name=FONT_FEATURE_IU)
    font = ET.SubElement(units, "unit", id=FONT_FEATURE_IU)
    license_element = ET.parse(ROOT / "features" / FONT_FEATURE / "feature.xml").find("license")
    ET.SubElement(font, "licenses").append(license_element)
    requirements = ET.SubElement(font, "requires")
    ET.SubElement(requirements, "required", name=MAIN_FEATURE_IU,
                  greedy="true" if font_pulls_base else "false")
    ET.SubElement(requirements, "required", name=FONT_BUNDLE)
    font_bundle = ET.SubElement(units, "unit", id=FONT_BUNDLE)
    if font_requires_ui:
        requirements = ET.SubElement(font_bundle, "requires")
        ET.SubElement(requirements, "requiredProperties", namespace=FONT_CAPABILITY,
                      match="(version>=1.0.0)")
    ui = ET.SubElement(units, "unit", id="jp.updateit.editroom.mcchappy.ui")
    ET.SubElement(ET.SubElement(ui, "provides"), "provided",
                  namespace=FONT_CAPABILITY, version="1.0.0")
    content = ET.tostring(metadata, encoding="unicode")
    artifacts = (
        '<?xml version="1.0" encoding="UTF-8"?>'
        '<repository name="test" type="artifact" version="1">'
        '<properties size="0"/><mappings size="0"/><artifacts size="0"/>'
        '</repository>'
    )
    ui_manifest = "Manifest-Version: 1.0\nRequire-Bundle: org.eclipse.ui\n"
    tools_manifest = (
        "Manifest-Version: 1.0\r\nRequire-Bundle: "
        "org.eclipse.jdt.core;resolution:=optional,\r\n"
        " org.eclipse.jdt.core.manipulation;resolution:=opti\r\n"
        " onal\r\n"
    )
    plugin_xml = (
        '<plugin><extension point="org.eclipse.ui.views"/>'
        '<extension point="org.eclipse.ui.preferencePages"/>'
        '<extension point="org.eclipse.core.runtime.preferences"/></plugin>'
    )
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        add_legal_files(archive, omit=omit_legal)
        archive.writestr("content.jar", nested_xml("content.xml", content))
        archive.writestr("artifacts.jar", nested_xml("artifacts.xml", artifacts))
        feature_xml = b"<feature/>" if missing_feature_license else feature_path.read_bytes()
        archive.writestr("features/jp.updateit.editroom.mcchappy.feature_1.0.0.dev001.jar", nested_jar({"feature.xml": feature_xml}))
        archive.writestr(f"features/{FONT_FEATURE}_1.0.0.dev001.jar", feature_jar(FONT_FEATURE))
        archive.writestr(f"plugins/{FONT_BUNDLE}_1.0.0.dev001.jar", real_bundle(FONT_BUNDLE, "", omit_asset))
        archive.writestr("plugins/jp.updateit.editroom.mcchappy.core_1.0.0.dev001.jar", licensed_bundle({
            "META-INF/MANIFEST.MF": "Manifest-Version: 1.0\n",
            "jp/updateit/editroom/mcchappy/core/CodexAppServerClient.class": b"class",
            "jp/updateit/editroom/mcchappy/core/DynamicToolProvider.class": b"class",
            "jp/updateit/editroom/mcchappy/core/svn/SvnCliInstaller.class": b"class",
        }, omit="NOTICE" if omit_bundle_notice else ""))
        archive.writestr("plugins/jp.updateit.editroom.mcchappy.ui_1.0.0.dev001.jar", licensed_bundle({
            **ui_assets(omit_asset),
            "META-INF/MANIFEST.MF": ui_manifest,
            "plugin.xml": plugin_xml,
            "jp/updateit/editroom/mcchappy/ui/CodexPlugin.class": b"class",
            "jp/updateit/editroom/mcchappy/ui/CodexView.class": b"class",
            "jp/updateit/editroom/mcchappy/ui/CodexPreferencePage.class": b"class",
            "jp/updateit/editroom/mcchappy/ui/EclipseToolSupport.class": b"class",
        }))
        archive.writestr("plugins/jp.updateit.editroom.mcchappy.tools.eclipse_1.0.0.dev001.jar", licensed_bundle({
            "META-INF/MANIFEST.MF": tools_manifest,
            "jp/updateit/editroom/mcchappy/tools/eclipse/ToolsPlugin.class": b"class",
            "jp/updateit/editroom/mcchappy/tools/eclipse/JdtEclipseToolProvider.class": b"class",
        }))
        archive.writestr("plugins/jp.updateit.editroom.mcchappy.svn.cli_1.0.0.dev001.jar", licensed_bundle({
            "META-INF/MANIFEST.MF": "Manifest-Version: 1.0\n",
            "jp/updateit/editroom/mcchappy/svn/cli/SvnCliPlugin.class": b"class",
            "jp/updateit/editroom/mcchappy/svn/cli/SvnCliBackend.class": b"class",
            "jp/updateit/editroom/mcchappy/svn/cli/SubclipseBackend.class": b"class",
        }))
        if foreign_bundle:
            archive.writestr("plugins/org.eclipse.ui_3.0.0.jar", nested_jar({"META-INF/MANIFEST.MF": "x"}))


def feature_jar(feature: str) -> bytes:
    return nested_jar({"feature.xml": (ROOT / "features" / feature / "feature.xml").read_bytes()})


def real_bundle(bundle: str, omit: str, omit_asset: str) -> bytes:
    entries = ui_assets(omit_asset) if bundle == "jp.updateit.editroom.mcchappy.ui" else {}
    if bundle == FONT_BUNDLE:
        entries.update({name: (ROOT / "plugins" / FONT_BUNDLE / name).read_bytes()
                        for name in FONT_ASSETS if name != omit_asset})
    entries["META-INF/MANIFEST.MF"] = b"Manifest-Version: 1.0\n"
    return licensed_bundle(entries, omit=omit)


def create_dropins(path: Path, *, omit_bundle_notice: bool = False, omit_asset: str = "") -> None:
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        add_legal_files(archive, "mc-chappy/")
        for feature in (MAIN_FEATURE, FONT_FEATURE):
            archive.writestr(f"mc-chappy/eclipse/features/{feature}_1.0.0.dev001.jar", feature_jar(feature))
        for bundle in OWN_BUNDLES:
            archive.writestr(f"mc-chappy/eclipse/plugins/{bundle}_1.0.0.dev001.jar",
                             real_bundle(bundle, "NOTICE" if omit_bundle_notice else "", omit_asset))



def create_zero_network_installer(path: Path, *, omit_bundle_notice: bool = False, omit_asset: str = "") -> None:
    root = "editroom-mc-chappy-zero-network-installer-1.0.0-dev001"
    scripts = {
        "install-payload.sh": "#!/bin/sh\n",
        "README.txt": "Zero-network dropins installer\n",
        "install-macos.command": "#!/bin/sh\ncp -R payload/mc-chappy /tmp/eclipse/dropins/mc-chappy\n",
        "uninstall-macos.command": "#!/bin/sh\nrm -rf /tmp/eclipse/dropins/mc-chappy\n",
        "install-linux.sh": "#!/bin/sh\ncp -R payload/mc-chappy /tmp/eclipse/dropins/mc-chappy\n",
        "uninstall-linux.sh": "#!/bin/sh\nrm -rf /tmp/eclipse/dropins/mc-chappy\n",
        "install-windows.ps1": "Copy-Item -Recurse payload\\mc-chappy C:\\eclipse\\dropins\\mc-chappy\n",
        "uninstall-windows.ps1": "Remove-Item -Recurse C:\\eclipse\\dropins\\mc-chappy\n",
    }
    with zipfile.ZipFile(path, "w", zipfile.ZIP_DEFLATED) as archive:
        add_legal_files(archive, f"{root}/")
        add_legal_files(archive, f"{root}/payload/mc-chappy/")
        for name, payload in scripts.items():
            archive.writestr(f"{root}/{name}", payload)
        for feature in (MAIN_FEATURE, FONT_FEATURE):
            archive.writestr(f"{root}/payload/mc-chappy/eclipse/features/{feature}_1.0.0.dev001.jar", feature_jar(feature))
        for bundle in OWN_BUNDLES:
            archive.writestr(f"{root}/payload/mc-chappy/eclipse/plugins/{bundle}_1.0.0.dev001.jar",
                             real_bundle(bundle, "NOTICE" if omit_bundle_notice else "", omit_asset))

        prefix = f"{root}/payload/mc-chappy/"
        for entry in list(archive.namelist()):
            if entry.startswith(prefix):
                digest = hashlib.sha256(archive.read(entry)).hexdigest()
                archive.writestr(f"{root}/checksums/{entry[len(prefix):]}.sha256", digest + "\n")

def main() -> int:
    with tempfile.TemporaryDirectory(prefix="codex-p2-test-") as temp:
        root = Path(temp)
        good = root / "good.zip"
        bad = root / "bad.zip"
        dropins = root / "dropins.zip"
        zero_network = root / "zero-network.zip"
        create_archive(good)
        validate(good)
        create_archive(bad, foreign_bundle=True)
        try:
            validate(bad)
        except AssertionError as error:
            if "foreign/platform bundles" not in str(error):
                raise
        else:
            raise AssertionError("platform bundle was not rejected")
        for options, expected in (
            ({"omit_legal": "LICENSE"}, "expected one license/notice entry: LICENSE"),
            ({"missing_feature_license": True}, "p2 feature license does not include"),
            ({"omit_bundle_notice": True}, "missing or has stale license/notice: NOTICE"),
            ({"missing_install_license": True}, "p2 install metadata does not include"),
            ({"main_requires_font": True}, "base p2 install unexpectedly depends"),
            ({"font_pulls_base": True}, "require the explicitly installed base feature"),
            ({"font_requires_ui": False}, "font p2 bundle must require the compatible UI capability"),
            ({"omit_asset": "fonts/NOTICES.txt"}, "missing or has stale font resource"),
        ):
            create_archive(bad, **options)
            try:
                validate(bad)
            except AssertionError as error:
                if expected not in str(error):
                    raise
            else:
                raise AssertionError("archive with missing license material was accepted")
        create_dropins(dropins)
        validate_dropins(dropins)
        create_zero_network_installer(zero_network)
        validate_zero_network_installer(zero_network)
        for create, check in ((create_dropins, validate_dropins),
                              (create_zero_network_installer, validate_zero_network_installer)):
            create(bad, omit_bundle_notice=True)
            try:
                check(bad)
            except AssertionError as error:
                if "missing or has stale license/notice: NOTICE" not in str(error):
                    raise
            else:
                raise AssertionError("archive with unlicensed bundle JAR was accepted")
        for create, check in ((create_archive, validate), (create_dropins, validate_dropins),
                              (create_zero_network_installer, validate_zero_network_installer)):
            for asset in UI_ASSETS:
                create(bad, omit_asset=asset)
                try:
                    check(bad)
                except AssertionError as error:
                    if f"missing or has stale UI resource: {asset}" not in str(error):
                        raise
                else:
                    raise AssertionError(f"{create.__name__} accepted missing {asset}")
    print("MINIMAL P2/DROPINS/ZERO-NETWORK VALIDATOR TEST PASSED")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
