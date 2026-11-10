#!/usr/bin/env bash
# Stage and sign the HMG-API mod (launcher tile "Dashcam") from the APK built by tools/build_local.sh.
#   tools/build_hmgapi_mod.sh [apk] [out dir] [hmg-api checkout]
# Author key: ~/.config/fitcamx-viofo/hmgapi-author.key (+ .pub). Keep it: a new key means a new
# mod UUID, and owners must remove the old mod before installing one signed with it.
set -euo pipefail
R=$(cd "$(dirname "$0")/.." && pwd)
APK=${1:-/tmp/fitcamx-viofo-build/Fitcamx.apk}
OUT=${2:-/tmp/fitcamx-viofo-build/hmgapi}
HMG=${3:-/tmp/hmgapi-src}
KEY=${HMGAPI_AUTHOR_KEY:-$HOME/.config/fitcamx-viofo/hmgapi-author.key}
S=$(mktemp -d); trap 'rm -rf "$S"' EXIT
mkdir -p "$S/app" "$S/icons" "$S/svc" "$OUT"
cp "$R/packaging/hmgapi-viofo/mod.json" "$R/packaging/hmgapi-viofo/open.sh" "$S/"
cp "$R/mod/svc/reboot.sh" "$S/svc/"
cp "$R"/mod/icons/*.png "$S/icons/"
cp "$APK" "$S/app/Fitcamx.apk"
VER=$(python3 -c 'import json,sys; print(json.load(open(sys.argv[1]))["version"])' "$R/packaging/hmgapi-viofo/mod.json")
SIGNED=$OUT/fitcamx-viofo-v$VER.hmgapi.zip
MARK=$(mktemp); trap 'rm -rf "$S" "$MARK"' EXIT
# sign.py also wraps the mod as a NEMESIS package with HMG-API's mknemesismod.sh, whose
# version rule rejects "-viofoN" versions. That last step is optional: the signed mod is
# what HMG-API installs, so only fail when no fresh signed zip came out.
if ! python3 "$R/tools/sign.py" "$S" "$OUT" "$KEY" "$HMG"; then
    if [ -f "$SIGNED" ] && [ "$SIGNED" -nt "$MARK" ]; then
        echo "note: NEMESIS wrapper not built (HMG-API's mknemesismod.sh rejects version $VER); signed mod is complete"
    else
        echo "build_hmgapi_mod: signing failed" >&2
        exit 1
    fi
fi
unzip -tq "$SIGNED"
sha256sum "$SIGNED"
