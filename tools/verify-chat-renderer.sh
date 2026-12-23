#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
if [ ! -d "$ROOT/.standalone-build/classes" ]; then
  "$ROOT/tools/verify-core.sh"
fi
python3 "$ROOT/tools/verify-chat-renderer.py"
