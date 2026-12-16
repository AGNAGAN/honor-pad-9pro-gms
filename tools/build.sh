#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/dist}"
SMALI_JAR="${SMALI_JAR:-}"

mkdir -p "$OUT_DIR"

echo "[*] Building static ARM64 suid binary..."
aarch64-linux-gnu-gcc -static -O2 -Wall -Wextra \
  "$ROOT_DIR/tools/suid.c" -o "$OUT_DIR/suid"
echo "[+] Built $OUT_DIR/suid"

# Prefer javac + d8 from tools/HonorNetworkControl.java: the checked-in .smali is a stale
# snapshot (older arg parsing / command formats) that silently diverges from the .java the
# scripts actually call. smali assembly is only a fallback when no JDK/SDK is available.
SDK_DIR="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-$SDK_DIR/build-tools/34.0.0}"
PLATFORM_JAR="$SDK_DIR/platforms/android-34/android.jar"
if [ -x "$BUILD_TOOLS/d8" ] && [ -f "$PLATFORM_JAR" ]; then
  echo "[*] Compiling HonorNetworkControl.java via javac + d8..."
  TMP_DEX_DIR="$(mktemp -d)"
  trap 'rm -rf "$TMP_DEX_DIR"' EXIT
  javac --release 17 -encoding UTF-8 -classpath "$PLATFORM_JAR" -d "$TMP_DEX_DIR" \
    "$ROOT_DIR/tools/HonorNetworkControl.java"
  "$BUILD_TOOLS/d8" --min-api 28 --lib "$PLATFORM_JAR" --output "$TMP_DEX_DIR" \
    "$TMP_DEX_DIR/HonorNetworkControl.class"
  cp -f "$TMP_DEX_DIR/classes.dex" "$OUT_DIR/network-control.dex"
  echo "[+] Built $OUT_DIR/network-control.dex"
elif [ -n "$SMALI_JAR" ] && [ -f "$SMALI_JAR" ]; then
  echo "[*] Assembling network-control.dex via $SMALI_JAR..."
  java -jar "$SMALI_JAR" assemble --api 34 \
    "$ROOT_DIR/tools/HonorNetworkControl.smali" -o "$OUT_DIR/network-control.dex"
  echo "[+] Built $OUT_DIR/network-control.dex"
else
  echo "[!] Neither Android SDK d8/android.jar nor smali.jar found to build network-control.dex" >&2
  exit 1
fi
