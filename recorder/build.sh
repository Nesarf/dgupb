#!/bin/bash
# Build the recorder APK with aapt2 + d8 + apksigner (no Gradle).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd -P)"
cd "$ROOT"
SDK="${ANDROID_SDK_ROOT:-/opt/android-sdk}"
AJ="$SDK/pf/android-34/android.jar"
BT="$SDK/bt/android-14"
R8_JAR="${R8_JAR:-/opt/r8/r8.jar}"
FFBUILD_DIR="${FFBUILD_DIR:-/opt/ffbuild}"
AAPT2="${AAPT2:-$(command -v aapt2 || echo /usr/bin/aapt2)}"
if [ -z "${JAVA_HOME:-}" ] && [ -x /usr/lib/jvm/java-21-openjdk-arm64/bin/javac ]; then
  JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64
fi
JAVAC="${JAVAC:-${JAVA_HOME:+$JAVA_HOME/bin/}javac}"
JAVA="${JAVA:-${JAVA_HOME:+$JAVA_HOME/bin/}java}"
KS="${RECORDER_KEYSTORE:-$ROOT/debug.keystore}"

rm -rf out/gen out/classes out/dex out/base.apk out/aligned.apk out/rec.apk out/res.zip
mkdir -p out/gen out/classes out/dex
if [ -d res ]; then
  "$AAPT2" compile --dir res -o out/res.zip >/dev/null
fi
"$AAPT2" link -o out/base.apk -I "$AJ" --manifest AndroidManifest.xml \
  -R out/res.zip --auto-add-overlay --java out/gen \
  --min-sdk-version 29 --target-sdk-version 34
if ! "$JAVAC" -source 11 -target 11 -cp "$AJ" -d out/classes \
  $(find src -name "*.java") out/gen/com/dsh/rec/R.java 2>/tmp/recorder-javac.log; then
  grep -E "error:" /tmp/recorder-javac.log | head -10
  echo "javac failed" >&2
  exit 1
fi
"$JAVA" -cp "$R8_JAR" com.android.tools.r8.D8 --lib "$AJ" --min-api 29 \
  --output out/dex $(find out/classes -name "*.class")

python3 - "$FFBUILD_DIR" <<'EOPY'
import os, sys, zipfile
ffdir = sys.argv[1]
src = zipfile.ZipFile('out/base.apk')
names = src.namelist()
order = ['resources.arsc', 'AndroidManifest.xml'] + \
        [n for n in names if n not in ('resources.arsc', 'AndroidManifest.xml')] + ['classes.dex']
with zipfile.ZipFile('out/aligned.apk', 'w') as out:
    for name in order:
        data = open('out/dex/classes.dex', 'rb').read() if name == 'classes.dex' else src.read(name)
        zi = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
        zi.compress_type = zipfile.ZIP_STORED if name == 'resources.arsc' else zipfile.ZIP_DEFLATED
        zi.external_attr = 0o644 << 16
        out.writestr(zi, data)
    if os.path.isdir(ffdir):
        for fn in sorted(os.listdir(ffdir)):
            if fn != 'libffmpegcli.so':
                continue
            zi = zipfile.ZipInfo('lib/arm64-v8a/' + fn, date_time=(2026, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            out.writestr(zi, open(os.path.join(ffdir, fn), 'rb').read())
EOPY

if [ ! -f "$KS" ]; then
  keytool -genkeypair -storetype JKS -keystore "$KS" -storepass android -keypass android \
    -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Monika,O=Monika,C=Monika" 2>/dev/null
fi
"$JAVA" -jar "$BT/lib/apksigner.jar" sign --ks "$KS" --ks-pass pass:android --key-pass pass:android \
  --out out/rec.apk out/aligned.apk
echo "built: $ROOT/out/rec.apk"
