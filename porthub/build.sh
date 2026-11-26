#!/usr/bin/env bash
# Builds PortHub's StS2 Mobile from an upstream release APK (no game files involved):
#   porthub/build.sh <upstream.apk> <out.apk> <version code> <version name>
# Needs: java 17+, python3, ANDROID_HOME with build-tools and a platform, APKTOOL_JAR, and for signing
# PORTHUB_KEYSTORE / PORTHUB_KEYSTORE_PASSWORD (alias "porthub"). Without them the APK is left unsigned.
set -euo pipefail
HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)"
UPSTREAM="$1"; OUT="$2"; CODE="$3"; NAME="$4"
WORK="${WORK:-$(mktemp -d)}"
BT="$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -1)"
PLATFORM="$(ls -d "$ANDROID_HOME"/platforms/android-* | sort -V | tail -1)/android.jar"
EXE=""; BAT=""
case "$(uname -s)" in MINGW*|MSYS*|CYGWIN*) EXE=".exe"; BAT=".bat" ;; esac

rm -rf "$WORK/dec" "$WORK/classes" "$WORK/dex"
java -jar "$APKTOOL_JAR" d -f -o "$WORK/dec" "$UPSTREAM"
python3 "$HERE/patch_decoded.py" "$WORK/dec" "$CODE" "$NAME"
mkdir -p "$WORK/dec/assets/porthub"
cp -r "$HERE/mod/PortHubDisclaimerFit" "$WORK/dec/assets/porthub/"

# PortHub's entry activity, compiled against android.jar only (it reaches the launcher through reflection).
mkdir -p "$WORK/classes" "$WORK/dex"
javac --release 11 -cp "$PLATFORM" -d "$WORK/classes" $(find "$HERE/src" -name '*.java')
"$BT/d8$BAT" --release --min-api 24 --lib "$PLATFORM" --output "$WORK/dex" $(find "$WORK/classes" -name '*.class')

java -jar "$APKTOOL_JAR" b -o "$WORK/unsigned.apk" "$WORK/dec"
# Add it as the next classesN.dex.
python3 - "$WORK/unsigned.apk" "$WORK/dex/classes.dex" <<'PY'
import re, sys, zipfile
apk, dex = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk) as z:
    nums = [int(m.group(1) or 1) for n in z.namelist() if (m := re.fullmatch(r"classes(\d*)\.dex", n))]
name = f"classes{max(nums) + 1}.dex"
with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex, name)
print("added", name)
PY
"$BT/zipalign$EXE" -p -f 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"
if [[ -n "${PORTHUB_KEYSTORE:-}" ]]; then
  "$BT/apksigner$BAT" sign --ks "$PORTHUB_KEYSTORE" --ks-key-alias porthub \
    --ks-pass env:PORTHUB_KEYSTORE_PASSWORD --key-pass env:PORTHUB_KEYSTORE_PASSWORD --out "$OUT" "$WORK/aligned.apk"
  "$BT/apksigner$BAT" verify "$OUT"
else
  cp "$WORK/aligned.apk" "$OUT"
  echo "unsigned (no PORTHUB_KEYSTORE)"
fi
ls -la "$OUT"
