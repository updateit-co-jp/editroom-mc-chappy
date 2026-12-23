#!/bin/sh
set -eu
SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
TARGET=${1:-}
[ -n "$TARGET" ] || { printf 'Usage: %s /path/to/eclipse\n' "$0" >&2; exit 2; }
TARGET=${TARGET%/}
if [ -d "$TARGET/plugins" ]; then ECLIPSE_ROOT=$TARGET;
elif [ -f "$TARGET" ] && [ "$(basename -- "$TARGET")" = eclipse ]; then ECLIPSE_ROOT=$(CDPATH= cd -- "$(dirname -- "$TARGET")" && pwd);
else printf 'ERROR: Eclipse installation not found: %s\n' "$TARGET" >&2; exit 1; fi
exec sh "$SCRIPT_DIR/install-payload.sh" "$SCRIPT_DIR" "$ECLIPSE_ROOT"
