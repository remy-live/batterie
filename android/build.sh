#!/bin/sh
# Construit batterie.apk sans Gradle.
# Besoin : JDK, ANDROID_HOME avec platforms;android-34 et build-tools;35.0.0,
# et KEYSTORE (+ KEYPASS) pour signer. Garde le même keystore d'une version
# à l'autre, sinon Android refusera la mise à jour.
set -e
cd "$(dirname "$0")"
BT="$ANDROID_HOME/build-tools/35.0.0"; JAR="$ANDROID_HOME/platforms/android-34/android.jar"
: "${KEYSTORE:?indique KEYSTORE}"; : "${KEYPASS:=android}"
rm -rf out && mkdir -p out/classes out/assets out/dex
cp ../index.html ../alphaTab.min.js ../pdf.min.js ../pdf.worker.min.js out/assets/
"$BT/aapt2" compile --dir res -o out/res.zip
"$BT/aapt2" link -o out/base.apk -I "$JAR" --manifest AndroidManifest.xml -A out/assets out/res.zip
javac -nowarn --release 8 -cp "$JAR" -d out/classes $(find src -name '*.java')
"$BT/d8" --min-api 23 --lib "$JAR" --output out/dex $(find out/classes -name '*.class')
(cd out/dex && zip -q -j ../base.apk classes.dex)
"$BT/zipalign" -f 4 out/base.apk out/aligned.apk
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "pass:$KEYPASS" --out out/batterie.apk out/aligned.apk
"$BT/apksigner" verify --print-certs out/batterie.apk | head -2
ls -l out/batterie.apk
