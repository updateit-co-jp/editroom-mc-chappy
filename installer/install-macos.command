#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)

fail() {
  printf 'ERROR: %s\n' "$1" >&2
  exit 1
}

resolve_root() {
  candidate=$1
  case "$candidate" in
    *.app|*.app/)
      candidate=${candidate%/}
      [ -d "$candidate/Contents/Eclipse" ] || fail "Not an Eclipse application bundle: $candidate"
      printf '%s\n' "$candidate/Contents/Eclipse"
      ;;
    */Contents/MacOS/eclipse)
      [ -f "$candidate" ] || fail "Eclipse launcher does not exist: $candidate"
      app_root=$(CDPATH= cd -- "$(dirname -- "$candidate")/../.." && pwd)
      [ -d "$app_root/Contents/Eclipse" ] || fail "Cannot resolve Eclipse root from: $candidate"
      printf '%s\n' "$app_root/Contents/Eclipse"
      ;;
    *)
      candidate=${candidate%/}
      if [ -d "$candidate/Contents/Eclipse" ]; then
        printf '%s\n' "$candidate/Contents/Eclipse"
      elif [ -d "$candidate/plugins" ]; then
        printf '%s\n' "$candidate"
      else
        fail "Specify Eclipse.app or its Contents/Eclipse directory"
      fi
      ;;
  esac
}

if [ "$#" -ge 1 ]; then
  TARGET_INPUT=$1
else
  printf 'Drag Eclipse.app here, then press Return: '
  IFS= read -r TARGET_INPUT
fi

ECLIPSE_ROOT=$(resolve_root "$TARGET_INPUT")
exec sh "$SCRIPT_DIR/install-payload.sh" "$SCRIPT_DIR" "$ECLIPSE_ROOT"
