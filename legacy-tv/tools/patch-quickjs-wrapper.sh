#!/usr/bin/env bash
#
# Regenerate app/libs/wrapper-android-2.1.0-api17.aar.
#
# Why: on Android 4.2 (API 17) bionic does not export __strchr_chk, which the
# upstream libquickjs-android-wrapper.so (wrapper-android:2.1.0) references.
# This script builds a tiny shim providing __strchr_chk, rewrites the wrapper
# .so to depend on it, keeps only armeabi-v7a, and lowers the manifest minSdk
# from 18 to 17.
#
# Requirements: curl, unzip, zip, patchelf, and an Android NDK (r26+).
# Set ANDROID_NDK_HOME, or have an NDK under $ANDROID_HOME/ndk.
set -euo pipefail

VERSION=2.1.0
NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
if [ -z "$NDK" ]; then
  NDK=$(ls -d "${ANDROID_HOME:-/opt/android-sdk}"/ndk/* 2>/dev/null | sort -V | tail -1 || true)
fi
[ -n "$NDK" ] || { echo "Set ANDROID_NDK_HOME to an Android NDK" >&2; exit 1; }

root="$(cd "$(dirname "$0")/.." && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

cc=$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/armv7a-linux-androideabi21-clang | head -1)

cat > "$work/quickjs_compat.c" <<'EOF'
/*
 * Minimal shim for libquickjs-android-wrapper.so on Android 4.2 (API 17).
 * The wrapper only fails to resolve two symbols on API 17:
 *   - __strchr_chk (bionic exports it from API 18)
 *   - log2         (bionic libm exports it from API 18)
 * Everything else it needs (__strlen_chk/__strcpy_chk/__memcpy_chk/...) is
 * already in the API 17 system libraries.
 */
#include <stddef.h>

extern char *strchr(const char *s, int c);
extern double log(double x);

char *__strchr_chk(const char *s, int c, size_t n) {
    (void) n;
    return strchr(s, c);
}

double log2(double x) {
    return log(x) * 1.4426950408889634074;
}
EOF

"$cc" -shared -fPIC -O2 -fno-builtin -D_FORTIFY_SOURCE=0 -lm \
  -Wl,-soname,libquickjs_compat.so -o "$work/libquickjs_compat.so" "$work/quickjs_compat.c"

curl -fsSL -o "$work/wrapper-android-$VERSION.aar" \
  "https://repo1.maven.org/maven2/wang/harlon/quickjs/wrapper-android/$VERSION/wrapper-android-$VERSION.aar"

mkdir "$work/aar"
(cd "$work/aar" && unzip -q "../wrapper-android-$VERSION.aar")
cp "$work/libquickjs_compat.so" "$work/aar/jni/armeabi-v7a/libquickjs_compat.so"
patchelf --add-needed libquickjs_compat.so \
  "$work/aar/jni/armeabi-v7a/libquickjs-android-wrapper.so"
rm -rf "$work/aar/jni/arm64-v8a" "$work/aar/jni/x86" "$work/aar/jni/x86_64"
sed -i 's/minSdkVersion="18"/minSdkVersion="17"/' "$work/aar/AndroidManifest.xml"

# Application modules can consume a local .aar; Android library modules cannot, so
# the patched AAR lives in :app rather than :quickjs.
mkdir -p "$root/app/libs"
rm -f "$root/app/libs/wrapper-android-$VERSION-api17.aar"
(cd "$work/aar" && zip -q -r "$root/app/libs/wrapper-android-$VERSION-api17.aar" .)
echo "Wrote $root/app/libs/wrapper-android-$VERSION-api17.aar"
