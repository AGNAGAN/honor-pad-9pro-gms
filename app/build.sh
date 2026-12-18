#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
APP_DIR="$ROOT_DIR/app"
SDK_DIR="${ANDROID_HOME:-/opt/android-sdk}"
BUILD_TOOLS="${ANDROID_BUILD_TOOLS:-$SDK_DIR/build-tools/34.0.0}"
PLATFORM_JAR="$SDK_DIR/platforms/android-34/android.jar"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/dist}"
DEPS_DIR="$APP_DIR/.deps"
WORK_DIR="$APP_DIR/build"

for tool in "$BUILD_TOOLS/aapt2" "$BUILD_TOOLS/aidl" "$BUILD_TOOLS/d8" "$BUILD_TOOLS/zipalign" "$BUILD_TOOLS/apksigner" "$PLATFORM_JAR"; do
  if [ ! -e "$tool" ]; then
    echo "[!] Missing Android SDK component: $tool" >&2
    exit 1
  fi
done

mkdir -p "$DEPS_DIR" "$OUT_DIR"
rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR"/{gen,obj,dex,assets,res_flat,apk}

# Always rebuild device helpers first so APKs never embed stale `suid` / `network-control.dex`.
echo "[*] Rebuilding device helpers (suid + network-control.dex)..."
"$ROOT_DIR/tools/build.sh"

# Download Shizuku 13.1.5 AARs if not cached
for pkg in aidl shared api provider; do
  if [ ! -f "$DEPS_DIR/${pkg}.jar" ]; then
    echo "[*] Fetching dev.rikka.shizuku:$pkg:13.1.5..."
    curl -fsSL "https://repo1.maven.org/maven2/dev/rikka/shizuku/${pkg}/13.1.5/${pkg}-13.1.5.aar" -o "$DEPS_DIR/${pkg}.aar"
    unzip -p "$DEPS_DIR/${pkg}.aar" classes.jar > "$DEPS_DIR/${pkg}.jar"
    rm -f "$DEPS_DIR/${pkg}.aar"
  fi
done

# Render launcher icon from assets/logo.svg if missing
mkdir -p "$APP_DIR/res/mipmap-xxxhdpi"
if [ ! -f "$APP_DIR/res/mipmap-xxxhdpi/ic_launcher.png" ]; then
  if command -v google-chrome >/dev/null 2>&1; then
    google-chrome --headless --no-sandbox --disable-gpu --window-size=192,192 --default-background-color=00000000 \
      --screenshot="$APP_DIR/res/mipmap-xxxhdpi/ic_launcher.png" "file://$ROOT_DIR/assets/logo.svg" 2>/dev/null
  fi
fi

# Populate assets bundled into the APK
cp -f "$OUT_DIR/suid" "$WORK_DIR/assets/suid"
cp -f "$OUT_DIR/network-control.dex" "$WORK_DIR/assets/network-control.dex"
cp -f "$ROOT_DIR/scripts/device/unblock_gms.sh" "$WORK_DIR/assets/unblock_gms.sh"
cp -f "$ROOT_DIR/scripts/device/gsf_rotate.sh" "$WORK_DIR/assets/gsf_rotate.sh"
cp -f "$ROOT_DIR/scripts/device/grant_perms_shell.sh" "$WORK_DIR/assets/grant_perms_shell.sh"
cp -f "$ROOT_DIR/scripts/device/post_rescan.sh" "$WORK_DIR/assets/post_rescan.sh"
if [ -n "${GL_SDY:-}" ] && [ -f "$GL_SDY" ]; then
  echo "[*] Embedding optional GL_SDY binary ($GL_SDY) into APK assets..."
  cp -f "$GL_SDY" "$WORK_DIR/assets/gl_sdy"
fi

echo "[*] Generating AIDL Java bindings..."
"$BUILD_TOOLS/aidl" -I"$APP_DIR/aidl" -o"$WORK_DIR/gen" "$APP_DIR/aidl/com/dytchem/rodgms/IShellWorker.aidl"

echo "[*] Compiling Android resources (aapt2)..."
"$BUILD_TOOLS/aapt2" compile --dir "$APP_DIR/res" -o "$WORK_DIR/res.zip"
"$BUILD_TOOLS/aapt2" link \
  -I "$PLATFORM_JAR" \
  --manifest "$APP_DIR/AndroidManifest.xml" \
  -A "$WORK_DIR/assets" \
  --java "$WORK_DIR/gen" \
  -o "$WORK_DIR/apk/unaligned.apk" \
  "$WORK_DIR/res.zip"

echo "[*] Compiling Java sources..."
SHIZUKU_CP="$DEPS_DIR/aidl.jar:$DEPS_DIR/shared.jar:$DEPS_DIR/api.jar:$DEPS_DIR/provider.jar"
mapfile -t JAVA_SOURCES < <(find "$APP_DIR/src" "$WORK_DIR/gen" -name "*.java" -print | LC_ALL=C sort)
javac --release 17 -encoding UTF-8 \
  -classpath "$PLATFORM_JAR:$SHIZUKU_CP" \
  -d "$WORK_DIR/obj" \
  "${JAVA_SOURCES[@]}"

echo "[*] Converting bytecode to DEX (d8)..."
mapfile -t COMPILED_CLASSES < <(find "$WORK_DIR/obj" -name "*.class" -print | LC_ALL=C sort)
"$BUILD_TOOLS/d8" --min-api 28 --lib "$PLATFORM_JAR" \
  --output "$WORK_DIR/dex" \
  "${COMPILED_CLASSES[@]}" \
  "$DEPS_DIR/aidl.jar" "$DEPS_DIR/shared.jar" "$DEPS_DIR/api.jar" "$DEPS_DIR/provider.jar"

echo "[*] Packaging & signing APK..."
cp -f "$WORK_DIR/apk/unaligned.apk" "$WORK_DIR/apk/with_dex.apk"
if command -v zip >/dev/null 2>&1; then
  (cd "$WORK_DIR/dex" && zip -q -u "$WORK_DIR/apk/with_dex.apk" classes*.dex)
else
  python3 - "$WORK_DIR/apk/with_dex.apk" "$WORK_DIR/dex" <<'PYEOF'
import glob, os, sys, zipfile
apk, dexdir = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk, "a") as z:
    for f in sorted(glob.glob(os.path.join(dexdir, "classes*.dex"))):
        z.write(f, os.path.basename(f))
PYEOF
fi
"$BUILD_TOOLS/zipalign" -f -p 4 "$WORK_DIR/apk/with_dex.apk" "$WORK_DIR/apk/aligned.apk"

KEYSTORE="$DEPS_DIR/debug.keystore"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v -keystore "$KEYSTORE" -storepass android -alias androiddebugkey -keypass android \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=ROD GMS Helper,O=Dytchem,C=CN" >/dev/null 2>&1
fi
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" --ks-pass pass:android --key-pass pass:android \
  --out "$OUT_DIR/RODGmsHelper.apk" \
  "$WORK_DIR/apk/aligned.apk"

"$BUILD_TOOLS/apksigner" verify --print-certs "$OUT_DIR/RODGmsHelper.apk"
ls -lh "$OUT_DIR/RODGmsHelper.apk"
