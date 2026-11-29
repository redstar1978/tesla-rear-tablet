#!/bin/bash
# Baut die App ohne Gradle (Android SDK: build-tools + platform android-34).
set -e
cd "$(dirname "$0")"
[ -f config.properties ] || { echo "config.properties fehlt – config.example.properties kopieren und ausfüllen"; exit 1; }
cfg() { grep -E "^$1=" config.properties | head -1 | cut -d= -f2- | tr -d '\r'; }
APP_ID=$(cfg APP_ID); VIN=$(cfg VIN); SPOTIFY=$(cfg SPOTIFY_CLIENT_ID); LAT=$(cfg LAT); LON=$(cfg LON)
SDK=${ANDROID_HOME:-$HOME/Android/Sdk}; BT=$SDK/build-tools/34.0.0; JAR=$SDK/platforms/android-34/android.jar
KS=${KEYSTORE:-$HOME/.android/debug.keystore}
rm -rf build; mkdir -p build/classes build/dex build/gen/fond/app
sed "s|@APP_ID@|$APP_ID|g" AndroidManifest.xml > build/AndroidManifest.xml
cat > build/gen/fond/app/Config.java <<JAVA
package fond.app;
/** Aus config.properties erzeugt – nicht von Hand bearbeiten. */
final class Config {
    static final String APP_ID = "$APP_ID";
    static final String VIN = "$VIN";
    static final String SPOTIFY_CLIENT_ID = "$SPOTIFY";
    static final double LAT = $LAT, LON = $LON;
}
JAVA
$BT/aapt2 compile --dir res -o build/res.zip
$BT/aapt2 link -I $JAR --manifest build/AndroidManifest.xml --rename-manifest-package "$APP_ID" -A assets -o build/base.apk build/res.zip --java build/gen --min-sdk-version 24 --target-sdk-version 28
javac -nowarn --release 8 -classpath $JAR -d build/classes $(find src build/gen -name '*.java') 2>&1 | grep -v "^Note:" | (! grep -E "error|^src")
$BT/d8 --min-api 24 --lib $JAR --output build/dex $(find build/classes -name '*.class')
cp build/base.apk build/unsigned.apk; (cd build/dex && zip -q ../unsigned.apk classes.dex)
$BT/zipalign -f 4 build/unsigned.apk build/aligned.apk
[ -f "$KS" ] || keytool -genkeypair -keystore "$KS" -storepass android -keypass android -alias androiddebugkey -dname "CN=Android Debug,O=Android,C=US" -keyalg RSA -validity 10000 >/dev/null
$BT/apksigner sign --ks "$KS" --ks-pass pass:android --out build/fond.apk build/aligned.apk
ls -la build/fond.apk
