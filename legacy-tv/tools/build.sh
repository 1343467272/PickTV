#!/usr/bin/env bash
#
# Reproducible local build for the Android 4.4 "PickTV Legacy" TV app.
#
# Toolchain (see legacy-tv/README.md for why these are pinned):
#   JDK 11
#   Android SDK platform 33 + build-tools 33.0.2
#   Python 3.8 (Chaquopy 12 is the newest release supporting minSdk 19)
#
# Usage:
#   JAVA_HOME=/path/to/jdk-11 \
#   PICKTV_LEGACY_BUILD_PYTHON=/path/to/python3.8 \
#   legacy-tv/tools/build.sh test lint assembleDebug assembleRelease
#
set -euo pipefail
cd "$(dirname "$0")/.."

: "${JAVA_HOME:?set JAVA_HOME to a JDK 11 installation}"
export ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
: "${PICKTV_LEGACY_BUILD_PYTHON:?set PICKTV_LEGACY_BUILD_PYTHON to a Python 3.8 executable}"

if [ ! -f local.properties ]; then
  printf 'sdk.dir=%s\n' "$ANDROID_HOME" > local.properties
fi

args=("$@")
if [ "${#args[@]}" -eq 0 ]; then
  args=(test lint assembleDebug assembleRelease)
fi

exec ./gradlew "${args[@]}" --console=plain
