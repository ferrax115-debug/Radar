#!/usr/bin/env bash
# Compila l'APK senza Android SDK (Ubuntu 24.04, JDK 21).
#   apt-get install aapt apksigner zipalign dalvik-exchange
# Uso: KEYSTORE=/percorso/chiave.jks KEYSTORE_PASS=... ./build.sh
# Se la chiave non esiste viene creata. Va conservata: senza, gli aggiornamenti non si installano.
set -euo pipefail
cd "$(dirname "$0")"
: "${KEYSTORE:?percorso della chiave di firma}" "${KEYSTORE_PASS:?password della chiave}"
export KEYSTORE_PASS
VERSION_CODE=1
VERSION_NAME=1.0
OUT=build
LIBS=${LIBS:-libs}
MAVEN=https://repo1.maven.org/maven2

fetch() {
    [ -s "$LIBS/$1" ] || curl -fsSL --retry 6 --retry-delay 20 --retry-all-errors -o "$LIBS/$1" "$MAVEN/$2"
}
mkdir -p "$LIBS"
fetch android-all.jar org/robolectric/android-all/14-robolectric-10818077/android-all-14-robolectric-10818077.jar

rm -rf "$OUT"
mkdir -p "$OUT"/{gen,classes}
aapt2 compile --dir res -o "$OUT/res.zip"
aapt2 link -o "$OUT/base.apk" -I "$LIBS/android-all.jar" --manifest AndroidManifest.xml \
    --java "$OUT/gen" --min-sdk-version 26 --target-sdk-version 34 \
    --version-code $VERSION_CODE --version-name $VERSION_NAME "$OUT/res.zip"
javac -nowarn -Xlint:-options --release 8 -encoding UTF-8 -cp "$LIBS/android-all.jar" -d "$OUT/classes" \
    $(find src "$OUT/gen" -name '*.java')
# dx non supporta le lambda: nel codice si usano classi anonime.
dalvik-exchange --dex --min-sdk-version=26 --output="$OUT/classes.dex" "$OUT/classes"
(cd "$OUT" && zip -q base.apk classes.dex)
zipalign -f 4 "$OUT/base.apk" "$OUT/aligned.apk"

[ -f "$KEYSTORE" ] || keytool -genkeypair -keystore "$KEYSTORE" -storepass:env KEYSTORE_PASS \
    -alias flash -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Flash Contatore"
apksigner sign --ks "$KEYSTORE" --ks-pass env:KEYSTORE_PASS --out FlashContatore.apk "$OUT/aligned.apk"
rm -f FlashContatore.apk.idsig
apksigner verify --verbose FlashContatore.apk | grep -E 'Verifies|v[23] scheme'
