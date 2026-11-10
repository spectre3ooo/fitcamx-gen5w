#!/usr/bin/env bash
# Plain-JVM checks for the app's pure-Java logic (no Android needed):
# CameraProfile, NovatekCgi (parsing + forbidden commands), AvcSps (SPS level patch), Mp4Probe (front clip codec) and LanDiscovery
# (interface filter, subnet enumeration, discovery against a fake camera on localhost),
# plus a source scan that no forbidden camera command appears as a literal.
set -euo pipefail
REPO=$(cd "$(dirname "$0")/../.." && pwd)
SRC=$REPO/app/src/fitcamx/app
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT

javac --release 8 -Xlint:-options -d "$T" \
    "$SRC/CameraProfile.java" "$SRC/NovatekCgi.java" "$SRC/LanDiscovery.java" "$SRC/AvcSps.java" "$SRC/Mp4Probe.java" \
    "$REPO/tools/jvm-checks/Checks.java"
java -Dfixtures="$REPO/tools/jvm-checks/fixtures" -cp "$T" Checks

# Static scan: no destructive / network-dropping command may be sent by the app.
# (NovatekCgi.java holds the block list itself, so it is excluded.)
bad=$(grep -rnE '(sendCgi(Command|Custom)\(\s*"(3003|3004|3010|3011|3013|3018|3032|3033|4003|4004|9222)"|cmd=(3003|3004|3010|3011|3013|3018|3032|3033|4003|4004|9222)([^0-9]|$))' \
      "$SRC" --include='*.java' | grep -v '/NovatekCgi.java:' || true)
if [ -n "$bad" ]; then
    echo "FAIL: forbidden camera command in app sources:"; echo "$bad"; exit 1
fi
echo "OK: no forbidden camera command literals in app sources"
