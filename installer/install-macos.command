#!/bin/sh
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
PAYLOAD="$SCRIPT_DIR/payload/mc-chappy"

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

[ -d "$PAYLOAD/eclipse/plugins" ] || fail "Installer payload is incomplete"
ECLIPSE_ROOT=$(resolve_root "$TARGET_INPUT")
DEST="$ECLIPSE_ROOT/dropins/mc-chappy"

printf 'Installing EDITROOM-mc-chappy into:\n  %s\n' "$DEST"
if [ -w "$ECLIPSE_ROOT" ]; then
  rm -rf "$DEST"
  mkdir -p "$ECLIPSE_ROOT/dropins"
  cp -R "$PAYLOAD" "$DEST"
else
  printf 'Administrator permission is required.\n'
  sudo rm -rf "$DEST"
  sudo mkdir -p "$ECLIPSE_ROOT/dropins"
  sudo cp -R "$PAYLOAD" "$DEST"
fi

printf '\nInstallation complete. No update site was contacted.\n'
printf 'Start Eclipse normally. Use -clean once only if the plug-in is not discovered.\n'
