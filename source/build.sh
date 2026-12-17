#!/bin/bash
# Builds one APK per ABI in a fresh temporary folder.
# Needs: aapt, dalvik-exchange, zipalign, apksigner, android-23 platform, python3.12, a youtubedl-android checkout.
set -e
cd "$(dirname "$0")"; LIB=${LIB:-../ytdla}; WHL=${WHL:-../whl}; J=/usr/lib/android-sdk/platforms/android-23/android.jar
VER=${VER:-1.0}; CODE=${CODE:-1}; O=$(mktemp -d); mkdir -p dist cache "$O/gen" "$O/cls"; unset JAVA_TOOL_OPTIONS
AA="aapt package -f -M AndroidManifest.xml -S res -I $J --min-sdk-version 24 --target-sdk-version 28 --version-name $VER"
$AA --version-code 1 -m -J "$O/gen" >/dev/null
javac -nowarn -Xlint:-options -encoding UTF-8 -source 8 -target 8 -bootclasspath $J -d "$O/cls" $(find java "$O/gen" -name '*.java')
dalvik-exchange --dex --min-sdk-version=24 --output="$O/classes.dex" "$O/cls"
[ -f ynnia-drop.keystore ] || keytool -genkeypair -keystore ynnia-drop.keystore -storepass nazzel-local -alias n -keyalg RSA -keysize 3072 -validity 12000 -dname CN=YNNIA 2>/dev/null
for ABI in ${ABIS:-arm64-v8a}; do
  D="$O/$ABI"; mkdir -p "$D/assets" "$D/lib/$ABI"
  python3.12 pack.py "$LIB" "$WHL" "$ABI" "cache/rt-$ABI.zip"
  cp "cache/rt-$ABI.zip" "$D/assets/rt.zip"; cp -r assets/ui "$D/assets/"
  cp "$LIB"/library/src/main/jniLibs/$ABI/{libpython,libqjs}.so "$LIB"/ffmpeg/src/main/jniLibs/$ABI/{libffmpeg,libffprobe}.so "$D/lib/$ABI/"
  N=1; [ $ABI = arm64-v8a ] && N=2
  $AA --version-code $((CODE*10+N)) -A "$D/assets" -0 zip -F "$O/$ABI.u" >/dev/null
  cp "$O/classes.dex" "$D/"; (cd "$D" && zip -q "$O/$ABI.u" classes.dex && zip -qr "$O/$ABI.u" lib)
  zipalign -f -p 4 "$O/$ABI.u" "$O/$ABI.a"
  apksigner sign --ks ynnia-drop.keystore --ks-pass pass:nazzel-local --min-sdk-version 24 --out dist/YNNIA-Drop-$VER-$ABI.apk "$O/$ABI.a"
  apksigner verify dist/YNNIA-Drop-$VER-$ABI.apk; ls -la dist/YNNIA-Drop-$VER-$ABI.apk
done
