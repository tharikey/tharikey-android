#!/usr/bin/env bash
# Cross-build the JNI engine bridge → the 4 ABI .so files, straight into the app's jniLibs. Runs on
# macOS (the NDK ships a darwin host toolchain; cargo-ndk owns all linker/sysroot config).
#
# Prereqs (once):
#   rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
#   cargo install cargo-ndk
#   Install the NDK via Android Studio → SDK Tools → "NDK (Side by side)" (r28+ for the 16 KB page-size
#   rule; on r27 or lower, add: -C link-arg=-Wl,-z,max-page-size=16384)
set -euo pipefail
cd "$(dirname "$0")/.."

# This machine's Studio-managed SDK.
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Documents/android-sdk}"

# Pick the NDK. cargo-ndk otherwise auto-grabs the *newest* dir — which could be a pre-release (this
# machine has r30-beta2 alongside r29 stable). Prefer an explicit ANDROID_NDK_HOME; else select the
# newest STABLE NDK (skip -rc/-beta/-alpha per its source.properties). Override: ANDROID_NDK_HOME=... build-jni.sh
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  for d in $(ls -1d "$ANDROID_HOME/ndk/"*/ 2>/dev/null | sort -Vr); do
    rev=$(grep '^Pkg.Revision' "$d/source.properties" 2>/dev/null | cut -d= -f2 | tr -d ' ')
    case "$rev" in *-rc*|*-beta*|*-alpha*) continue ;; esac
    ANDROID_NDK_HOME="${d%/}"; break
  done
fi
if [ -z "${ANDROID_NDK_HOME:-}" ] || [ ! -d "$ANDROID_NDK_HOME" ]; then
  echo "✗ no stable NDK under $ANDROID_HOME/ndk/ — install via Android Studio → SDK Tools → NDK (Side by side)." >&2
  exit 1
fi
export ANDROID_NDK_HOME
echo "• using NDK: $ANDROID_NDK_HOME"

# arm64-v8a + x86_64 cover real 64-bit devices + emulator (enough for a scaffold / dev loop). The 32-bit
# pair (armeabi-v7a, x86) is added for release; append -t armeabi-v7a -t x86 when you want them.
# The crate lives in jni/; run cargo-ndk there, output to the app's jniLibs (absolute path).
OUT="$PWD/engine/src/main/jniLibs"
( cd jni && cargo ndk -t arm64-v8a -t x86_64 -o "$OUT" build --release )

echo
echo "→ .so files in engine/src/main/jniLibs/<abi>/libtharikey_android.so"
find engine/src/main/jniLibs -name '*.so' 2>/dev/null | sort || true
