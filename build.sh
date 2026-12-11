#!/usr/bin/env bash
# Builds the Thorium Sync Desktop LSPosed module.
#
# Local build (needs JDK 17, Android build-tools and android.jar):
#   ANDROID_JAR=/path/to/android.jar BUILD_TOOLS=/path/to/build-tools ./build.sh
#
# CI build (GitHub Actions): the workflow sets both variables and calls this script.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
BUILD="$ROOT/build"
OUT_APK="$ROOT/thorium-sync-desktop-v1.0.0.apk"
KEYSTORE="$ROOT/debug-release.keystore"

# Tool locations. ANDROID_JAR must point at an android.jar (API 35 recommended).
ANDROID_JAR="${ANDROID_JAR:-/usr/share/android-sdk/platforms/android-35/android.jar}"
BUILD_TOOLS="${BUILD_TOOLS:-/usr/share/android-sdk/build-tools/34.0.0}"
KEY_ALIAS="${KEY_ALIAS:-thoriumsyd}"
KEY_PASS="${KEY_PASS:-android123}"

if [ ! -f "$ANDROID_JAR" ]; then
  echo "ERROR: ANDROID_JAR not found: $ANDROID_JAR" >&2
  exit 1
fi
for tool in d8 aapt aapt2 zipalign apksigner; do
  if [ ! -x "$BUILD_TOOLS/$tool" ]; then
    echo "ERROR: $tool not found in BUILD_TOOLS=$BUILD_TOOLS" >&2
    exit 1
  fi
done

rm -rf "$BUILD"
mkdir -p "$BUILD/stub-classes" "$BUILD/app-classes" "$BUILD/dex" "$BUILD/res"

# 1. Compile the compileOnly Xposed API stubs (NOT shipped in the final classes.dex).
javac --release 11 -cp "$ANDROID_JAR" -d "$BUILD/stub-classes" \
  $(find "$ROOT/stubs" -name '*.java')

# 2. Compile the module sources against android.jar + the stubs.
javac --release 11 -cp "$ANDROID_JAR:$BUILD/stub-classes" -d "$BUILD/app-classes" \
  $(find "$ROOT/src" -name '*.java')

# 3. Convert ONLY the app classes to DEX.
"$BUILD_TOOLS/d8" --min-api 29 --lib "$ANDROID_JAR" --output "$BUILD/dex" \
  $(find "$BUILD/app-classes" -name '*.class')

# 4. Compile and link the resources with aapt2.
"$BUILD_TOOLS/aapt2" compile --dir "$ROOT/res" -o "$BUILD/res/compiled.zip"
"$BUILD_TOOLS/aapt2" link -o "$BUILD/unsigned.apk" \
  -I "$ANDROID_JAR" \
  --manifest "$ROOT/AndroidManifest.xml" \
  --min-sdk-version 29 --target-sdk-version 35 \
  "$BUILD/res/compiled.zip"

# 5. Add the DEX payload and the xposed_init asset.
(cd "$BUILD/dex" && "$BUILD_TOOLS/aapt" add "$BUILD/unsigned.apk" classes.dex)
(cd "$ROOT/assets" && "$BUILD_TOOLS/aapt" add "$BUILD/unsigned.apk" xposed_init)

# 6. Align.
"$BUILD_TOOLS/zipalign" -f -p 4 "$BUILD/unsigned.apk" "$BUILD/aligned.apk"

# 7. Sign with a local debug key (generated on first run).
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -v -keystore "$KEYSTORE" -storepass "$KEY_PASS" -keypass "$KEY_PASS" \
    -alias "$KEY_ALIAS" -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=ThoriumSyncDesktop, O=Boolforge, C=ES"
fi

"$BUILD_TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEY_PASS" \
  --key-pass "pass:$KEY_PASS" --v1-signing-enabled true --v2-signing-enabled true \
  --v3-signing-enabled true --out "$OUT_APK" "$BUILD/aligned.apk"
"$BUILD_TOOLS/apksigner" verify --verbose "$OUT_APK"

ls -lh "$OUT_APK"
sha256sum "$OUT_APK"
