#!/usr/bin/env bash
# Compila Lavagna.apk senza Android Studio.
# Serve: apt install aapt apksigner zipalign dalvik-exchange, un JDK, e
# ANDROID_JAR = android.jar di API 34 (o org.robolectric:android-all 14 da Maven Central).
# KEYSTORE = chiave di firma: conservala, senza la stessa chiave non si aggiorna l'app installata.
set -euo pipefail
cd "$(dirname "$0")"
: "${ANDROID_JAR:?imposta ANDROID_JAR}"
KEYSTORE=${KEYSTORE:-lavagna.jks}; PASS=${KEYSTORE_PASS:-lavagna}
rm -rf build; mkdir -p build/gen build/classes
[ -f "$KEYSTORE" ] || keytool -genkeypair -keystore "$KEYSTORE" -storepass "$PASS" -alias lavagna \
  -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Lavagna"
aapt package -f -m -J build/gen -M AndroidManifest.xml -S res -I "$ANDROID_JAR" -F build/raw.apk
javac -nowarn --release 8 -cp "$ANDROID_JAR" -d build/classes \
  $(find src build/gen -name '*.java')
dalvik-exchange --dex --min-sdk-version=27 --output=build/classes.dex build/classes
(cd build && aapt add raw.apk classes.dex >/dev/null)
zipalign -f 4 build/raw.apk build/aligned.apk
apksigner sign --ks "$KEYSTORE" --ks-pass "pass:$PASS" --out Lavagna.apk build/aligned.apk
rm -f Lavagna.apk.idsig
apksigner verify --verbose Lavagna.apk | head -4
