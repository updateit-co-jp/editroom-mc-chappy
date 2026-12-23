#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
BUILD="$ROOT/.slash-command-build"
rm -rf "$BUILD"
mkdir -p "$BUILD/classes"

javac --release 21 -encoding UTF-8 -Xlint:all -Werror \
  -d "$BUILD/classes" \
  "$ROOT/plugins/jp.updateit.editroom.mcchappy.ui/src/jp/updateit/editroom/mcchappy/ui/SlashCommandSupport.java" \
  "$ROOT/standalone/smoke/SlashCommandSupportTestMain.java"

java -cp "$BUILD/classes" jp.updateit.editroom.mcchappy.ui.SlashCommandSupportTestMain
