#!/usr/bin/env bash
set -euo pipefail

ROOT="$(cd "$(dirname "$0")" && pwd)"
SDK="C:/Users/volcano/AppData/Local/Android/Sdk"
BT="$SDK/build-tools/30.0.3"
AJAR="$SDK/platforms/android-30/android.jar"
JBR="C:/Program Files/Android/Android Studio/jbr/bin"
KS="C:/Users/volcano/.android/debug.keystore"

BUILD="$ROOT/build"
OUT="$ROOT/output"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex" "$OUT"

echo "[1/6] aapt2 compile resources"
cd "$ROOT"
"$BT/aapt2.exe" compile --dir res -o "$BUILD/res.flata"

echo "[2/6] aapt2 link manifest -> base.apk (+R.java)"
"$BT/aapt2.exe" link -o "$BUILD/base.apk" \
  -I "$AJAR" \
  --manifest "$ROOT/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 19 --target-sdk-version 19 \
  --version-code 1 --version-name 1.0 \
  "$BUILD/res.flata"

echo "[3/6] javac -> .class (Java 8 syntax, bootclasspath = android.jar)"
"$JBR/javac.exe" -source 8 -target 8 -encoding UTF-8 \
  -bootclasspath "$AJAR" \
  -d "$BUILD/classes" \
  $(find "$ROOT/src" "$BUILD/gen" -name '*.java')

echo "[4/6] d8 -> classes.dex (min-api 19 => DEX 035)"
"$JBR/java.exe" -cp "$BT/lib/d8.jar" com.android.tools.r8.D8 \
  --min-api 19 --lib "$AJAR" \
  --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class')

echo "[5/6] merge dex into apk + zipalign"
python - "$BUILD/base.apk" "$BUILD/dex/classes.dex" "$BUILD/merged.apk" <<'PY'
import sys, zipfile, shutil
base, dex, out = sys.argv[1], sys.argv[2], sys.argv[3]
shutil.copyfile(base, out)
with zipfile.ZipFile(out, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(dex, 'classes.dex')
PY
"$BT/zipalign.exe" -f -p 4 "$BUILD/merged.apk" "$BUILD/aligned.apk"

echo "[6/6] apksigner sign (v1+v2)"
"$JBR/java.exe" -jar "$BT/lib/apksigner.jar" sign \
  --ks "$KS" --ks-key-alias androiddebugkey \
  --ks-pass pass:android --key-pass pass:android \
  --v1-signing-enabled true --v2-signing-enabled true \
  --out "$OUT/jdread-ha-control.apk" \
  "$BUILD/aligned.apk"

echo "DONE: $OUT/jdread-ha-control.apk"
ls -lh "$OUT/jdread-ha-control.apk"
