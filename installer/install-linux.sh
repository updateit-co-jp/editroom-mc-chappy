#!/bin/sh
set -eu
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
PAYLOAD="$SCRIPT_DIR/payload/mc-chappy"
TARGET=${1:-}
[ -n "$TARGET" ] || { printf 'Usage: %s /path/to/eclipse\n' "$0" >&2; exit 2; }
TARGET=${TARGET%/}
if [ -d "$TARGET/plugins" ]; then ECLIPSE_ROOT=$TARGET;
elif [ -f "$TARGET" ] && [ "$(basename -- "$TARGET")" = eclipse ]; then ECLIPSE_ROOT=$(CDPATH= cd -- "$(dirname -- "$TARGET")" && pwd);
else printf 'ERROR: Eclipse installation not found: %s\n' "$TARGET" >&2; exit 1; fi
[ -d "$PAYLOAD/eclipse/plugins" ] || { printf 'ERROR: Installer payload is incomplete\n' >&2; exit 1; }
DEST="$ECLIPSE_ROOT/dropins/mc-chappy"
if [ -w "$ECLIPSE_ROOT" ]; then rm -rf "$DEST"; mkdir -p "$ECLIPSE_ROOT/dropins"; cp -R "$PAYLOAD" "$DEST";
else sudo rm -rf "$DEST"; sudo mkdir -p "$ECLIPSE_ROOT/dropins"; sudo cp -R "$PAYLOAD" "$DEST"; fi
printf 'Installed to %s. No update site was contacted.\n' "$DEST"
