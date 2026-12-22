#!/usr/bin/env bash
# Build app/src/main/assets/scrcpy-server from the official scrcpy sources.
#
# The scrcpy protocol changes between versions: when changing VERSION, also update ScrcpyServer.VERSION and review the
# protocol code in io.github.mumtazaziz.scrcpy.protocol.
#
# Requires ANDROID_HOME with platforms/android-37.2 and build-tools/37.0.0.
set -euo pipefail

VERSION=5.1
COMMIT=3d624f8bab1295f3e8afc104296024128f62189a

ROOT=$(cd "$(dirname "$0")/.." && pwd)
: "${ANDROID_HOME:?ANDROID_HOME must be set}"
WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

git -c advice.detachedHead=false clone --quiet --depth 1 --branch "v$VERSION" \
  https://github.com/Genymobile/scrcpy "$WORK/scrcpy"
[[ $(git -C "$WORK/scrcpy" rev-parse HEAD) == "$COMMIT" ]] || { echo "Unexpected commit for v$VERSION" >&2; exit 1; }

mkdir "$WORK/out"
BUILD_DIR="$WORK/out" bash "$WORK/scrcpy/server/build_without_gradle.sh"
mkdir -p "$ROOT/app/src/main/assets"
cp "$WORK/out/scrcpy-server" "$ROOT/app/src/main/assets/scrcpy-server"
sha256sum "$ROOT/app/src/main/assets/scrcpy-server"
