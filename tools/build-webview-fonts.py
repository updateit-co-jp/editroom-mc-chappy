#!/usr/bin/env python3
"""Reproduce the checked-in assets offline; NOT required for the Eclipse build.

Use Python 3.13 with fonttools==4.61.1 and brotli==1.2.0.
Pass the unmodified UDEVGothic_NF_v2.2.0.zip and an output directory.
The archive is never extracted, and only the two named faces are opened.
"""
import argparse
import hashlib
import io
from pathlib import Path
from zipfile import ZipFile

import brotli
import fontTools
from fontTools.ttLib import TTFont

ARCHIVE_SHA256 = "45faeef7b5d8bc591bcc5887a2ca0c5fb9028066f18a5a52cd6f10b7d655ba37"
FAMILY = "Codex Transcript Mono"


def convert(raw, style):
    font = TTFont(io.BytesIO(raw), recalcTimestamp=False)
    if font["name"].getDebugName(1) != "UDEV Gothic NF" or font["name"].getDebugName(2) != style:
        raise ValueError("unexpected face")
    names = {1: FAMILY, 3: f"{FAMILY} {style} 2.2.0.1", 4: f"{FAMILY} {style}",
             6: f"CodexTranscriptMono-{style}"}
    for record in font["name"].names:
        if record.nameID in names:
            record.string = names[record.nameID].encode(record.getEncoding())

    # Preserve author, copyright, source and license metadata in both platforms'
    # name records. Do not alter outlines, hinting, layout or character coverage.
    font.flavor = "woff2"
    output = io.BytesIO()
    font.save(output)
    result = TTFont(io.BytesIO(output.getvalue()))
    for rec in font["name"].names:
        saved = result["name"].getName(rec.nameID, rec.platformID, rec.platEncID, rec.langID)
        if not saved or saved.toUnicode() != rec.toUnicode():
            raise ValueError(f"name record {rec.nameID} did not round-trip")
    cmap = result.getBestCmap()
    if cmap != font.getBestCmap() or result["hmtx"].metrics != font["hmtx"].metrics:
        raise ValueError("font coverage or advances changed")
    for cp, width in [(0x41, 1024), (0x3042, 2048), (0x8A9E, 2048), (0x2500, 1024),
                      (0xE0B0, 1024), (0xF015, 1024), (0xF02A1, 1024)]:
        if result["hmtx"][cmap[cp]][0] != width:
            raise ValueError(f"unexpected width at U+{cp:04X}")
    return output.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("archive", type=Path)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    if (fontTools.__version__, brotli.__version__) != ("4.61.1", "1.2.0"):
        parser.error("use fonttools==4.61.1 and brotli==1.2.0")
    data = args.archive.read_bytes()
    if hashlib.sha256(data).hexdigest() != ARCHIVE_SHA256:
        parser.error("expected the original UDEVGothic_NF_v2.2.0.zip")
    args.output.mkdir(parents=True, exist_ok=True)
    with ZipFile(io.BytesIO(data)) as archive:
        for style in ("Regular", "Bold"):
            raw = archive.read(f"UDEVGothic_NF_v2.2.0/UDEVGothicNF-{style}.ttf")
            result = convert(raw, style)
            target = args.output / f"transcript-{style.lower()}.woff2"
            target.write_bytes(result)
            print(hashlib.sha256(result).hexdigest(), len(result), target.name)


if __name__ == "__main__":
    main()
