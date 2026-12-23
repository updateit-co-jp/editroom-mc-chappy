#!/bin/sh
set -eu
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
"$ROOT/tools/verify-all.sh"
"$ROOT/mvnw" -B -ntp clean verify "$@"
python3 "$ROOT/tools/collect-build-output.py"
