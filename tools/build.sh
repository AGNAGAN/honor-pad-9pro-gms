#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/dist}"
ANDROID_HOME="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-$ANDROID_HOME/build-tools/34.0.0}"
PLATFORM_JAR="$ANDROID_HOME/platforms/android-34/android.jar"

for tool in aarch64-linux-gnu-gcc javac java; do
  if ! command -v "$tool" >/dev/null 2>&1; then
    echo "[!] Missing build dependency: $tool" >&2
    exit 1
  fi
done
if [ ! -x "$BUILD_TOOLS/d8" ] || [ ! -f "$PLATFORM_JAR" ]; then
  echo "[!] Missing Android SDK component: $BUILD_TOOLS/d8 or $PLATFORM_JAR" >&2
  exit 1
fi

mkdir -p "$OUT_DIR"

echo "[*] Building static ARM64 suid binary..."
aarch64-linux-gnu-gcc -static -O2 -Wall -Wextra \
  "$ROOT_DIR/tools/suid.c" -o "$OUT_DIR/suid"
echo "[+] Built $OUT_DIR/suid"

echo "[*] Compiling HonorNetworkControl.java via javac + d8..."
TMP_DEX_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DEX_DIR"' EXIT
javac --release 17 -encoding UTF-8 -classpath "$PLATFORM_JAR" -d "$TMP_DEX_DIR" \
  "$ROOT_DIR/tools/HonorNetworkControl.java"
"$BUILD_TOOLS/d8" --min-api 28 --lib "$PLATFORM_JAR" --output "$TMP_DEX_DIR" \
  "$TMP_DEX_DIR/HonorNetworkControl.class"
cp -f "$TMP_DEX_DIR/classes.dex" "$OUT_DIR/network-control.dex"
echo "[+] Built $OUT_DIR/network-control.dex"
