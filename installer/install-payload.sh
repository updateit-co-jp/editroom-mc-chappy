#!/bin/sh
# Arguments: package root (beside this script), Eclipse installation root.
# Staging and backup are outside dropins so Eclipse cannot discover them.
set -eu
package=$1
root=$(CDPATH= cd -- "$2" && pwd -P)
payload="$package/payload/mc-chappy"
hashes="$package/checksums"
dropins="$root/dropins"
dest="$dropins/mc-chappy"
txn="$root/.mc-chappy-install"
fail() { printf 'ERROR: %s\n' "$*" >&2; exit 1; }
[ -d "$root/plugins" ] || fail "Invalid Eclipse root: $root"
[ ! -L "$dropins" ] && [ ! -L "$dest" ] || fail "Linked installation destination is unsupported"
[ -d "$payload" ] && [ -d "$hashes" ] || fail 'Incomplete installer: missing payload or checksums'
if command -v sha256sum >/dev/null; then digest() { as_owner sha256sum "$1"; }
elif command -v shasum >/dev/null; then digest() { as_owner shasum -a 256 "$1"; }
else fail 'SHA-256 utility not available'; fi
admin=no
if [ ! -w "$root" ] || { [ -d "$dropins" ] && [ ! -w "$dropins" ]; }; then admin=yes; fi
as_owner() { if [ "$admin" = yes ]; then sudo "$@"; else "$@"; fi; }
device() { stat -c '%d' "$1" 2>/dev/null || stat -f '%d' "$1"; }
as_owner mkdir -p "$dropins"
root_device=$(device "$root") || fail "Cannot inspect file system: $root"
dropins_device=$(device "$dropins") || fail "Cannot inspect file system: $dropins"
[ "$root_device" = "$dropins_device" ] || fail 'Cannot switch atomically across different file systems'
umask 077
as_owner mkdir -m 700 "$txn" || fail "Installer is busy or recovery is pending: $txn"
stage="$txn/new"
backup="$txn/previous"
saved=no
finish() {
    status=$?
    trap - EXIT HUP INT TERM
    if as_owner test -d "$backup" && [ "$saved" = no ]; then
        if as_owner test -e "$dest" || ! as_owner mv "$backup" "$dest"; then
            printf 'ERROR: old installation preserved at %s; stop Eclipse and restore it manually.\n' "$backup" >&2
            exit 1
        fi
    fi
    as_owner rm -rf "$txn" || { printf 'ERROR: cleanup needed: %s\n' "$txn" >&2; exit 1; }
    if [ "$status" -eq 0 ] && [ "$saved" = yes ]; then
        printf 'Installed to %s. No update site was contacted.\n' "$dest"
    fi
    exit "$status"
}
trap finish EXIT
trap 'exit 1' HUP INT TERM
# Use product-readable file modes even when launchers elevate for a system-wide Eclipse.
as_owner mkdir -m 755 "$stage"
for dir in eclipse eclipse/features eclipse/plugins LICENSES; do as_owner mkdir -m 755 "$stage/$dir"; done
stage_file() {
    rel=$1
    src="$payload/$rel"
    sum="$hashes/$rel.sha256"
    [ -f "$src" ] && [ ! -L "$src" ] && [ -s "$sum" ] && [ ! -L "$sum" ] || fail "Missing file/checksum: $rel"
    expected=$(tr -d '\r\n' < "$sum")
    case "$expected" in *[!0-9a-fA-F]*|'') fail "Invalid checksum: $rel";; esac
    [ "${#expected}" -eq 64 ] || fail "Invalid checksum: $rel"
    as_owner cp "$src" "$stage/$rel"
    as_owner chmod 644 "$stage/$rel"
    line=$(digest "$stage/$rel") || fail "Cannot read staged file: $rel"
    [ "${line%% *}" = "$expected" ] || fail "Checksum mismatch: $rel"
}
version=''
stage_jar() {
    dir=$1; id=jp.updateit.editroom.mcchappy.$2
    set -- "$payload/eclipse/$dir/${id}_"*.jar
    [ "$#" -eq 1 ] && [ -f "$1" ] || fail "Expected exactly one $id JAR"
    name=${1##*/}; v=${name#${id}_}; v=${v%.jar}
    case "$v" in ''|*[!0-9a-zA-Z_.-]*) fail "Invalid version: $name";; esac
    [ -z "$version" ] || [ "$version" = "$v" ] || fail "Mixed payload versions: $name"
    version=$v; stage_file "eclipse/$dir/$name"
}
for id in core ui fonts svn.cli tools.eclipse; do stage_jar plugins "$id"; done
for id in feature fonts.feature; do stage_jar features "$id"; done
for rel in LICENSE NOTICE THIRD_PARTY_NOTICES.md THIRD_PARTY_NOTICES_ja.md LICENSES/Apache-2.0.txt; do stage_file "$rel"; done
if [ -e "$dest" ]; then
    [ -d "$dest" ] || fail "Not a directory: $dest"
    as_owner mv "$dest" "$backup"
fi
as_owner mv "$stage" "$dest"
saved=yes
