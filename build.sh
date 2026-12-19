#!/usr/bin/env bash
# Збірка APK без Gradle: aapt2 → javac → d8 → zipalign → apksigner. Кілька секунд, мало RAM.
#   ./build.sh              — debug-збірка
#   RELEASE=1 ./build.sh    — реліз, підпис ключем ~/airpen-release.jks (спитає пароль)
set -euo pipefail
cd "$(dirname "$0")"
SDK="${ANDROID_HOME:-$HOME/Android/sdk}"
BT="$SDK/build-tools/36.0.0"
JAR="$SDK/platforms/android-36/android.jar"
rm -rf build && mkdir -p build/classes build/dex

"$BT/aapt2" compile --dir res -o build/res.zip
"$BT/aapt2" link -o build/base.apk -I "$JAR" --manifest AndroidManifest.xml \
  --min-sdk-version 33 --target-sdk-version 36 --java build/gen build/res.zip

javac -J-Xmx256m --release 17 -encoding UTF-8 -classpath "$JAR" -d build/classes $(find src build/gen -name '*.java')
"$BT/d8" --min-api 33 --lib "$JAR" --output build/dex $(find build/classes -name '*.class')

cp build/base.apk build/unsigned.apk
(cd build/dex && zip -q -u ../unsigned.apk classes.dex)
"$BT/zipalign" -f 4 build/unsigned.apk build/aligned.apk

if [ "${RELEASE:-0}" = "1" ]; then
  # Реліз: підпис твоїм ключем. apksigner сам спитає пароль — він ніде не зберігається.
  KS="${AIRPEN_KEYSTORE:-$HOME/airpen-release.jks}"
  "$BT/apksigner" sign --ks "$KS" --ks-key-alias airpen --out airpen.apk build/aligned.apk
else
  # Розробка: локальний debug-ключ (створюється автоматично, у git не потрапляє)
  [ -f debug.keystore ] || keytool -genkeypair -keystore debug.keystore -storepass android -keypass android \
    -alias debug -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Air Pen Debug" >/dev/null 2>&1
  "$BT/apksigner" sign --ks debug.keystore --ks-pass pass:android --out airpen.apk build/aligned.apk
fi
rm -f airpen.apk.idsig
echo "APK: $(pwd)/airpen.apk ($(du -h airpen.apk | cut -f1))"
