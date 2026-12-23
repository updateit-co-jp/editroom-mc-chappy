#!/bin/sh
set -eu
fail() { printf 'ERROR: %s\n' "$1" >&2; exit 1; }
if [ "$#" -ge 1 ]; then TARGET_INPUT=$1; else printf 'Drag Eclipse.app here, then press Return: '; IFS= read -r TARGET_INPUT; fi
TARGET_INPUT=${TARGET_INPUT%/}
if [ -d "$TARGET_INPUT/Contents/Eclipse" ]; then
  ECLIPSE_ROOT="$TARGET_INPUT/Contents/Eclipse"
elif [ -d "$TARGET_INPUT/plugins" ]; then
  ECLIPSE_ROOT="$TARGET_INPUT"
else
  case "$TARGET_INPUT" in
    */Contents/MacOS/eclipse)
      [ -f "$TARGET_INPUT" ] || fail "Eclipse launcher not found: $TARGET_INPUT"
      APP_ROOT=$(CDPATH= cd -- "$(dirname -- "$TARGET_INPUT")/../.." && pwd)
      [ -d "$APP_ROOT/Contents/Eclipse" ] || fail "Cannot resolve Eclipse root from: $TARGET_INPUT"
      ECLIPSE_ROOT="$APP_ROOT/Contents/Eclipse"
      ;;
    *) fail "Specify Eclipse.app, its Contents/Eclipse directory, or its Contents/MacOS/eclipse launcher" ;;
  esac
fi
DEST="$ECLIPSE_ROOT/dropins/mc-chappy"
if [ -w "$ECLIPSE_ROOT" ]; then rm -rf "$DEST"; else sudo rm -rf "$DEST"; fi
printf 'Removed %s\n' "$DEST"
