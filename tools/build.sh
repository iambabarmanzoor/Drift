#!/usr/bin/env bash
# Drift Player. Copyright (c) 2026 Babar Manzoor. All rights reserved.
# Builds DriftPlayer.apk with no Gradle. Needs: java, ecj.jar, android.jar (API 23+), dx.jar,
# apksigner.jar + apksig.jar, python3 with Pillow.
# Point SDKJ at the folder holding those jars.
set -euo pipefail
cd "$(dirname "$0")/.."
SDKJ="${SDKJ:-$HOME/sdk/root/usr/share/java}"
ANDROID_JAR="${ANDROID_JAR:-$SDKJ/com.android.android-23.jar}"
OUT="${OUT:-build}"
rm -rf "$OUT" && mkdir -p "$OUT/classes"

# Compile-time stubs for a few newer Android APIs (tools/stubs): compiled first, put ahead of the
# platform library, and never packaged. The device's real classes are used at runtime.
mkdir -p "$OUT/stubs"
java -cp "$SDKJ/ecj.jar" org.eclipse.jdt.internal.compiler.batch.Main \
  -source 8 -target 8 -nowarn -encoding UTF-8 \
  -bootclasspath "$ANDROID_JAR" -d "$OUT/stubs" $(find tools/stubs -name "*.java")

java -cp "$SDKJ/ecj.jar" org.eclipse.jdt.internal.compiler.batch.Main \
  -source 8 -target 8 -nowarn -encoding UTF-8 \
  -bootclasspath "$OUT/stubs:$ANDROID_JAR" -d "$OUT/classes" $(find src -name "*.java")

java -jar "$SDKJ/com.android.dx.jar" --dex --min-sdk-version=23 \
  --output="$OUT/classes.dex" "$OUT/classes"

python3 tools/build.py "$OUT/classes.dex" "$OUT/unsigned.apk" "$OUT/icon.png"

KS="${KS:-tools/drift.keystore}"
# The signing key never goes in the repo. Its password comes from the environment: KS_PASS=... bash tools/build.sh
: "${KS_PASS:?Set KS_PASS to the signing key password}"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -alias drift -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$KS_PASS" -keypass "$KS_PASS" -dname "CN=Babar Manzoor, O=Drift"
fi
export KS_PASS
java -cp "$SDKJ/apksigner.jar:$SDKJ/apksig.jar" com.android.apksigner.ApkSignerTool sign \
  --ks "$KS" --ks-pass env:KS_PASS --ks-key-alias drift --min-sdk-version 23 \
  --out "$OUT/DriftPlayer.apk" "$OUT/unsigned.apk"
java -cp "$SDKJ/apksigner.jar:$SDKJ/apksig.jar" com.android.apksigner.ApkSignerTool verify "$OUT/DriftPlayer.apk"
echo "Built $OUT/DriftPlayer.apk"
