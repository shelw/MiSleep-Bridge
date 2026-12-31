#!/usr/bin/env bash
#
# Phase 7 Android build.
#
# This host is aarch64; the Android SDK build-tools 35 aapt2 is x86_64 and
# cannot execute here. The script therefore uses:
#   - kotlinc (JVM) for Kotlin
#   - SDK d8.jar (JVM) for dexing
#   - Ubuntu's arm64 aapt (API 34 platform jar) for binary manifest + assets
#   - SDK apksigner (JVM) for v2/v3 signing
#
# The source of truth remains the standard Android layout under app/.
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
ANDROID_HOME="${ANDROID_HOME:-/root/android-sdk}"
COMPILE_JAR="${COMPILE_JAR:-$ANDROID_HOME/platforms/android-35/android.jar}"
AAPT_JAR="${AAPT_JAR:-$ANDROID_HOME/platforms/android-34/android.jar}"
BUILD_TOOLS="${BUILD_TOOLS:-$ANDROID_HOME/build-tools/35.0.0}"
KOTLINC="${KOTLINC:-/opt/kotlinc/bin/kotlinc}"
AAPT="${AAPT:-aapt}"
KEYSTORE="${KEYSTORE:-$ROOT/keystore/misleep-debug.keystore}"
KEY_ALIAS="${KEY_ALIAS:-misleep}"
STORE_PASS="${STORE_PASS:-android}"
KEY_PASS="${KEY_PASS:-android}"

BUILD="$ROOT/build"
OUT_APK="$BUILD/MiSleepBridge-0.15.0-debug.apk"
RES="$ROOT/app/src/main/res"
GEN="$BUILD/gen"

test -f "$ROOT/app/libs/misleep-core.jar" || { echo "missing Phase 6 core jar"; exit 1; }
test -f "$ROOT/app/libs/gson-2.11.0.jar" || { echo "missing gson jar"; exit 1; }
test -f "$KEYSTORE" || { echo "missing keystore: $KEYSTORE"; exit 1; }

rm -rf "$BUILD/classes" "$BUILD/dex" "$GEN"
mkdir -p "$BUILD/classes" "$BUILD/dex" "$GEN"

echo "== resources + R.java =="
rm -f "$BUILD/base.apk"
"$AAPT" package -f \
  -M "$ROOT/app/src/main/AndroidManifest.xml" \
  -S "$RES" \
  -A "$ROOT/app/src/main/assets" \
  -I "$AAPT_JAR" \
  -J "$GEN" \
  -F "$BUILD/base.apk"

javac -source 8 -target 8 -Xlint:-options \
  -classpath "$COMPILE_JAR" \
  -d "$BUILD/classes" \
  "$GEN/R.java"

CP="$BUILD/classes:$COMPILE_JAR"
while IFS= read -r jar; do
  CP="$CP:$jar"
done < <(find "$ROOT/app/libs" "$ROOT/libs/runtime" -name '*.jar' -print | sort)

echo "== Kotlin compile =="
"$KOTLINC" -classpath "$CP" -jvm-target 1.8 -d "$BUILD/classes" \
  $(find "$ROOT/app/src/main/java" -name '*.kt' -print | sort)

jar cf "$BUILD/app-classes.jar" -C "$BUILD/classes" .

D8_INPUTS=("$BUILD/app-classes.jar")
for jar in "$ROOT"/app/libs/*.jar; do
  D8_INPUTS+=("$jar")
done
for jar in "$ROOT"/libs/runtime/*.jar; do
  case "$(basename "$jar")" in
    listenablefuture-1.0.jar)
      # Guava 31.1-android already contains ListenableFuture.
      ;;
    *)
      D8_INPUTS+=("$jar")
      ;;
  esac
done

echo "== D8 =="
java -Xmx2g -cp "$BUILD_TOOLS/lib/d8.jar" com.android.tools.r8.D8 \
  --min-api 26 --lib "$COMPILE_JAR" --output "$BUILD/dex" "${D8_INPUTS[@]}"

echo "== aapt manifest + assets =="
rm -f "$OUT_APK"

(cd "$BUILD/dex" && zip -q -j "$BUILD/base.apk" classes*.dex)

echo "== sign =="
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass "pass:$STORE_PASS" --key-pass "pass:$KEY_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT_APK" "$BUILD/base.apk"

"$BUILD_TOOLS/apksigner" verify --verbose "$OUT_APK" | head -8
echo "== APK =="
ls -lh "$OUT_APK"
sha256sum "$OUT_APK"
"$AAPT" dump badging "$OUT_APK" | head -12

SHARED="/sdcard/Download/DSH-Go"
if [ -d "$SHARED" ]; then
  cp "$OUT_APK" "$SHARED/MiSleepBridge-0.15.0-debug.apk"
  echo "copied to $SHARED/MiSleepBridge-0.15.0-debug.apk"
fi
