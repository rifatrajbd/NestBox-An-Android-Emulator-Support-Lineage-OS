#!/bin/bash
# Builds NestBox's apps for inside a machine into app/src/main/assets/guest/common, from where
# NestBox puts them there:
#   scripts/guest_home  importing from the phone, the default icon layout and the web links
#   scripts/guest_root  the root manager, only in machines with root on
#   scripts/guest_overlay  hides "Connected devices" in Settings (no code, only a resource)
#
# Usage: scripts/build_guest_home.sh <android-sdk-dir>   (needs platforms;android-35, build-tools;35.0.0, a JDK)
#   Signs with key.jks and key.pass next to the sources; without them it makes a key of its own.
#   Machines only accept an update of these apps with the same key.
set -euo pipefail

SDK="$1"
HERE="$(cd "$(dirname "$0")" && pwd)"
BT="$SDK/build-tools/35.0.0"
JAR="$SDK/platforms/android-35/android.jar"
AAPT="$BT/aapt2"; [ -x "$AAPT" ] || AAPT="$BT/aapt2.exe"
ALIGN="$BT/zipalign"; [ -x "$ALIGN" ] || ALIGN="$BT/zipalign.exe"
build() { # <source folder> <app name>
cd "$HERE/$1"
OUT="../../build/$1"
DST="../../app/src/main/assets/guest/common/system/product/app/$2"

mkdir -p "$OUT/gen" "$OUT/classes" "$DST"
"$AAPT" compile --dir res -o "$OUT/res.zip"
"$AAPT" link -I "$JAR" --manifest AndroidManifest.xml --java "$OUT/gen" -o "$OUT/base.apk" "$OUT/res.zip"
javac -nowarn --release 11 -cp "$JAR" -d "$OUT/classes" $(find src "$OUT/gen" -name '*.java')
java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 --release --min-api 26 --lib "$JAR" --output "$OUT" $(find "$OUT/classes" -name '*.class')
(cd "$OUT" && jar uf base.apk classes.dex)
"$ALIGN" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
[ -f key.pass ] || echo "local-$RANDOM$RANDOM$RANDOM" > key.pass
[ -f key.jks ] || keytool -genkeypair -keystore key.jks -alias key -keyalg RSA -keysize 2048 -validity 10000 -dname CN=NestBox -storepass:file key.pass
java -jar "$BT/lib/apksigner.jar" sign --v4-signing-enabled false --ks key.jks --ks-pass file:key.pass --out "$DST/$2.apk" "$OUT/aligned.apk"
echo "built $(stat -c %s "$DST/$2.apk") bytes at assets/guest/common/system/product/app/$2"
}
build guest_home NestBoxHome
build guest_root NestBoxRoot

overlay() { # no code; signed with the key of guest_home
cd "$HERE/guest_overlay"
OUT="../../build/guest_overlay"
DST="../../app/src/main/assets/guest/common/vendor/overlay"
mkdir -p "$OUT" "$DST"
"$AAPT" compile --dir res -o "$OUT/res.zip"
"$AAPT" link -I "$JAR" --manifest AndroidManifest.xml --no-resource-deduping -o "$OUT/base.apk" "$OUT/res.zip"
"$ALIGN" -f 4 "$OUT/base.apk" "$OUT/aligned.apk"
java -jar "$BT/lib/apksigner.jar" sign --v4-signing-enabled false --ks ../guest_home/key.jks --ks-pass file:../guest_home/key.pass --out "$DST/NestBoxSettings.apk" "$OUT/aligned.apk"
echo "built $(stat -c %s "$DST/NestBoxSettings.apk") bytes at assets/guest/common/vendor/overlay/NestBoxSettings.apk"
}
overlay
