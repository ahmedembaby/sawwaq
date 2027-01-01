#!/bin/bash
# Builds and signs the APK. Works in the sandbox and on a GitHub runner:
# every path comes from an env var with a local default.
set -e
BT="${BT:-/tmp/android/sdk/build-tools/34.0.0}"
JH="${JH:-/tmp/android/jdk17}"
AJ="${AJ:-/tmp/android/sdk/platforms/android-34/android.jar}"
KS="${KS:-/tmp/android/sawwaq.jks}"
KS_PASS="${KS_PASS:-sawwaq2027}"
ALIAS="${ALIAS:-sawwaq}"
SRC="$(cd "$(dirname "$0")" && pwd)"
OUT="${OUT:-/tmp/build-sawwaq}"
rm -rf "$OUT"; mkdir -p "$OUT/res" "$OUT/classes" "$OUT/dex" "$OUT/gen"

"$BT/aapt2" compile --dir "$SRC/res" -o "$OUT/res/res.zip"
"$BT/aapt2" link -o "$OUT/base.apk" --manifest "$SRC/AndroidManifest.xml" \
  -I "$AJ" --java "$OUT/gen" --min-sdk-version 26 --target-sdk-version 34 \
  "$OUT/res/res.zip"

find "$SRC/src" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
"$JH/bin/javac" -source 8 -target 8 -encoding UTF-8 -bootclasspath "$AJ" \
  -d "$OUT/classes" @"$OUT/sources.txt"

find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BT/d8" --lib "$AJ" --min-api 26 --output "$OUT/dex" @"$OUT/classes.txt"

cd "$OUT/dex" && zip -q "$OUT/base.apk" classes.dex
cd "$OUT"
"$BT/zipalign" -f 4 base.apk aligned.apk
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$KS_PASS" --key-pass "pass:$KS_PASS" \
  --v1-signing-enabled true --v2-signing-enabled true --out sawwaq.apk aligned.apk
"$BT/apksigner" verify sawwaq.apk
ls -la sawwaq.apk
