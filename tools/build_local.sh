#!/usr/bin/env bash
# Linux build of the FITCAMX app (VIOFO / LAN fork) and its standalone NEMESIS package.
#
#   tools/build_local.sh            # JVM checks, APK, NEMESIS package
#   OUT_DIR=/tmp/x tools/build_local.sh
#
# Unlike tools/build_package.py (Windows, author keys, HMG-API mod signing) this signs
# the APK v1-only with a local keystore and packages it as a plain NEMESIS application
# (id local.fitcamx-viofo, kind=apk). NEMESIS installs the APK itself, so no package
# signing is involved.
#
# Needs: JDK 17 (javac, java, keytool), zip/unzip, Android SDK with build-tools 34.0.0
# and platforms;android-19 (sdkmanager --sdk_root=$HOME/android-sdk "platforms;android-19").
set -euo pipefail

REPO=$(cd "$(dirname "$0")/.." && pwd)
SDK=${ANDROID_SDK:-$HOME/android-sdk}
BT=${BUILD_TOOLS:-$SDK/build-tools/34.0.0}
ANDROID_JAR=${ANDROID_JAR:-$SDK/platforms/android-19/android.jar}
OUT=${OUT_DIR:-/tmp/fitcamx-viofo-build}
KEYDIR=${KEYDIR:-$HOME/.config/fitcamx-viofo}
KEYSTORE=$KEYDIR/release.keystore
PASSFILE=$KEYDIR/keystore.pass
KEY_ALIAS=fitcamx-viofo
PKG_ID=local.fitcamx-viofo

die() { echo "build_local: $*" >&2; exit 1; }
step() { echo; echo "== $*"; }

for t in javac java keytool zip unzip sha256sum; do command -v $t >/dev/null || die "$t not found"; done
for f in "$BT/aapt" "$BT/d8" "$BT/zipalign" "$BT/apksigner" "$ANDROID_JAR"; do
    [ -e "$f" ] || die "missing $f"
done

MANIFEST=$REPO/app/AndroidManifest.xml
VERSION=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$MANIFEST")
VCODE=$(sed -n 's/.*android:versionCode="\([^"]*\)".*/\1/p' "$MANIFEST")
[ -n "$VERSION" ] || die "no versionName in $MANIFEST"
echo "FITCAMX $VERSION ($VCODE) -> $OUT"
echo "android.jar: $ANDROID_JAR"

B=$OUT/work
rm -rf "$B"
mkdir -p "$B/gen" "$B/classes" "$B/apicheck" "$B/dex" "$B/apk" "$B/pkg/app"

step "[1/8] JVM checks (pure-Java logic)"
if [ "${SKIP_JVM_CHECKS:-0}" != 1 ]; then
    "$REPO/tools/jvm-checks/run.sh"
fi

step "[2/8] R.java (aapt)"
"$BT/aapt" package -m -J "$B/gen" -M "$MANIFEST" -S "$REPO/app/res" -I "$ANDROID_JAR"

mapfile -t SRCS < <(find "$REPO/app/src" "$B/gen" -name '*.java' | sort)
LIBS=$(find "$REPO/app/libs" -name '*.jar' | sort | tr '\n' ':')
LIBS=${LIBS%:}

step "[3/8] javac --release 8 (${#SRCS[@]} files)"
javac --release 8 -Xlint:-options -nowarn -encoding UTF-8 \
    -cp "$ANDROID_JAR:$LIBS" -d "$B/classes" "${SRCS[@]}"

step "[4/8] API 19 check: recompile with android-19 as the boot class path"
# --release 8 resolves java.* against the JDK 8 API; this pass resolves every class,
# java.* included, against API 19's android.jar, so nothing newer than KitKat links.
javac -source 8 -target 8 -Xlint:-options -nowarn -encoding UTF-8 \
    -bootclasspath "$ANDROID_JAR" -cp "$LIBS" -d "$B/apicheck" "${SRCS[@]}"
echo "  OK: sources compile against API 19 only"

step "[5/8] d8 --min-api 19"
# The prebuilt libvlc.jar references android.media.AudioDeviceCallback (API 23, only used
# on API 23+) and androidx.lifecycle.Observer (DisplayManager, unused here). d8 needs those
# types only to desugar interface methods, so they are given as --classpath (resolved, never
# packaged): API 34's android.jar and a one-interface stub. The app's own code was already
# checked against API 19 in step 4; any other d8 warning still fails the build.
NEWER_JAR=${NEWER_ANDROID_JAR:-$SDK/platforms/android-34/android.jar}
[ -f "$NEWER_JAR" ] || die "missing $NEWER_JAR (d8 classpath for libvlc.jar desugaring)"
mkdir -p "$B/stubs"
javac --release 8 -Xlint:-options -d "$B/stubs" $(find "$REPO/tools/d8-stubs" -name '*.java')
(cd "$B/stubs" && zip -q -r "$B/d8-stubs.jar" .)
mapfile -t CLASSES < <(find "$B/classes" -name '*.class' | sort)
D8_LOG=$B/d8.log
"$BT/d8" --release --min-api 19 --lib "$ANDROID_JAR" \
    --classpath "$NEWER_JAR" --classpath "$B/d8-stubs.jar" --output "$B/dex" \
    ${LIBS//:/ } "${CLASSES[@]}" 2>&1 | tee "$D8_LOG"
if grep -qiE 'missing class|warning' "$D8_LOG"; then
    die "d8 reported warnings (see $D8_LOG)"
fi
echo "  classes.dex: $(stat -c %s "$B/dex/classes.dex") bytes, no d8 warnings"

step "[6/8] APK: resources, dex, native libs, zipalign"
UNSIGNED=$B/apk/unsigned.apk
"$BT/aapt" package -f -M "$MANIFEST" -S "$REPO/app/res" -I "$ANDROID_JAR" -F "$UNSIGNED"
STAGE=$B/apk/stage
mkdir -p "$STAGE/lib"
cp "$B/dex/classes.dex" "$STAGE/"
cp -r "$REPO/app/src/main/jniLibs/." "$STAGE/lib/"
(cd "$STAGE" && zip -q -X "$UNSIGNED" classes.dex && zip -q -X -0 -r "$UNSIGNED" lib)
"$BT/zipalign" -f 4 "$UNSIGNED" "$B/apk/aligned.apk"

step "[7/8] Sign v1-only ($KEYSTORE)"
if [ ! -f "$KEYSTORE" ]; then
    echo "  creating a new local keystore"
    (umask 077; mkdir -p "$KEYDIR"; head -c 24 /dev/urandom | base64 | tr -d '/+=' > "$PASSFILE")
    keytool -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 \
        -storepass:file "$PASSFILE" -keypass:file "$PASSFILE" -alias "$KEY_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 15000 -dname "CN=FITCAMX VIOFO local build" >/dev/null
    chmod 600 "$KEYSTORE"
fi
APK=$OUT/Fitcamx.apk
"$BT/apksigner" sign --ks "$KEYSTORE" --ks-pass "file:$PASSFILE" --ks-key-alias "$KEY_ALIAS" \
    --min-sdk-version 19 --v1-signing-enabled true --v2-signing-enabled false \
    --v3-signing-enabled false --v4-signing-enabled false \
    --out "$APK" "$B/apk/aligned.apk"
"$BT/apksigner" verify --min-sdk-version 19 -v "$APK" | grep -E 'Verified|v1 scheme|v2 scheme|v3 scheme'
"$BT/aapt" dump badging "$APK" | grep -E "^package:|^sdkVersion|^targetSdkVersion|^launchable-activity|^native-code"

step "[8/8] NEMESIS package $PKG_ID"
sed "s/@VERSION@/$VERSION/g" "$REPO/packaging/nemesis-viofo/NEMESIS.data.in" > "$B/pkg/NEMESIS.data"
cp "$APK" "$B/pkg/app/Fitcamx.apk"
ZIPOUT=$OUT/$PKG_ID.zip
rm -f "$ZIPOUT"
(cd "$B/pkg" && find . -exec touch -d '2026-01-01 00:00:00' {} + && zip -q -X -r "$ZIPOUT" NEMESIS.data app)
unzip -t "$ZIPOUT" | tail -1
unzip -l "$ZIPOUT"

echo
echo "APK:     $APK"
echo "Package: $ZIPOUT"
sha256sum "$APK" "$ZIPOUT"
