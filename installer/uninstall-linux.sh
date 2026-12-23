#!/bin/sh
set -eu
TARGET=${1:-}
[ -n "$TARGET" ] || { printf 'Usage: %s /path/to/eclipse\n' "$0" >&2; exit 2; }
TARGET=${TARGET%/}
if [ -d "$TARGET/plugins" ]; then ECLIPSE_ROOT=$TARGET;
elif [ -f "$TARGET" ] && [ "$(basename -- "$TARGET")" = eclipse ]; then ECLIPSE_ROOT=$(CDPATH= cd -- "$(dirname -- "$TARGET")" && pwd);
else printf 'ERROR: Eclipse installation not found: %s\n' "$TARGET" >&2; exit 1; fi
DEST="$ECLIPSE_ROOT/dropins/mc-chappy"
if [ -w "$ECLIPSE_ROOT" ]; then rm -rf "$DEST"; else sudo rm -rf "$DEST"; fi
printf 'Removed %s\n' "$DEST"
