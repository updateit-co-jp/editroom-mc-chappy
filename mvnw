#!/bin/sh
# Project-local Maven bootstrap for Codex for Eclipse.
# Pins Maven 3.9.11 because Tycho 5.0.3 is not compatible with Maven 3.9.9.
set -eu

BASE_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
MAVEN_VERSION=3.9.11
WRAPPER_DIR="$BASE_DIR/.mvn/wrapper"
MAVEN_HOME="$WRAPPER_DIR/apache-maven-$MAVEN_VERSION"
DIST_DIR="$WRAPPER_DIR/dists"
DEFAULT_URL="https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$MAVEN_VERSION/apache-maven-$MAVEN_VERSION-bin.tar.gz"
DIST_URL=${MAVEN_DISTRIBUTION_URL:-$DEFAULT_URL}
ARCHIVE="$DIST_DIR/apache-maven-$MAVEN_VERSION-bin.tar.gz"
CHECKSUM="$ARCHIVE.sha512"

fail() {
  printf '%s\n' "ERROR: $*" >&2
  exit 1
}

verify_java() {
  command -v java >/dev/null 2>&1 || fail "java was not found in PATH. Install JDK 21 and set JAVA_HOME."
  JAVA_VERSION=$(java -version 2>&1 | sed -n '1{s/.*version "\([0-9][0-9]*\).*/\1/p;}')
  [ -n "$JAVA_VERSION" ] || fail "Unable to determine Java version."
  [ "$JAVA_VERSION" -ge 21 ] || fail "JDK 21 or newer is required; detected Java $JAVA_VERSION."
}

download() {
  url=$1
  out=$2
  if command -v curl >/dev/null 2>&1; then
    curl --fail --location --retry 3 --connect-timeout 20 --output "$out" "$url"
  elif command -v wget >/dev/null 2>&1; then
    wget --tries=3 --timeout=20 --output-document="$out" "$url"
  else
    fail "Neither curl nor wget is available to download Maven."
  fi
}

verify_checksum() {
  expected=$(awk 'NF {print $1; exit}' "$CHECKSUM")
  [ -n "$expected" ] || fail "Downloaded Maven SHA-512 file is empty."
  if command -v sha512sum >/dev/null 2>&1; then
    actual=$(sha512sum "$ARCHIVE" | awk '{print $1}')
  elif command -v shasum >/dev/null 2>&1; then
    actual=$(shasum -a 512 "$ARCHIVE" | awk '{print $1}')
  elif command -v openssl >/dev/null 2>&1; then
    actual=$(openssl dgst -sha512 "$ARCHIVE" | awk '{print $NF}')
  else
    fail "No SHA-512 tool found (sha512sum, shasum, or openssl)."
  fi
  [ "$actual" = "$expected" ] || fail "Maven archive SHA-512 verification failed."
}

install_maven() {
  mkdir -p "$DIST_DIR"
  tmpdir="$WRAPPER_DIR/.install-$$"
  rm -rf "$tmpdir"
  mkdir -p "$tmpdir"
  trap 'rm -rf "$tmpdir"' EXIT HUP INT TERM

  printf '%s\n' "Downloading Apache Maven $MAVEN_VERSION..." >&2
  download "$DIST_URL" "$ARCHIVE"
  download "$DIST_URL.sha512" "$CHECKSUM"
  verify_checksum

  tar -xzf "$ARCHIVE" -C "$tmpdir"
  [ -x "$tmpdir/apache-maven-$MAVEN_VERSION/bin/mvn" ] || fail "Maven archive layout is invalid."
  rm -rf "$MAVEN_HOME"
  mv "$tmpdir/apache-maven-$MAVEN_VERSION" "$MAVEN_HOME"
  rm -rf "$tmpdir"
  trap - EXIT HUP INT TERM
}

verify_java
if [ ! -x "$MAVEN_HOME/bin/mvn" ]; then
  install_maven
fi

# Always execute from the reactor root so module-relative paths and output
# locations are deterministic even when mvnw is invoked through another cwd.
cd "$BASE_DIR"
exec "$MAVEN_HOME/bin/mvn" "$@"
