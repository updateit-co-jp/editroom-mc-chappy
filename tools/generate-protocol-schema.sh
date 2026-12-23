#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
OUT="$ROOT/protocol/schema/upstream"
PROJECTION="$ROOT/protocol/schema/codex-eclipse-selected.schema.json"
DTO="$ROOT/plugins/jp.updateit.editroom.mcchappy.core/src/jp/updateit/editroom/mcchappy/core/dto/generated/ProtocolDtos.java"
EXPECTED=$(tr -d '\r\n ' < "$ROOT/protocol/codex-version.lock")
ACTUAL=$(codex --version | awk '{print $NF}')

if [ "$ACTUAL" != "$EXPECTED" ]; then
  echo "Codex version mismatch: expected $EXPECTED, actual $ACTUAL" >&2
  exit 1
fi

rm -rf "$OUT"
mkdir -p "$OUT"
codex app-server generate-json-schema --out "$OUT"
python3 "$ROOT/tools/generate-protocol-dtos.py" \
  --schema "$PROJECTION" \
  --upstream-schema "$OUT" \
  --output "$DTO"
echo "Generated and validated App Server DTOs for Codex $ACTUAL"
