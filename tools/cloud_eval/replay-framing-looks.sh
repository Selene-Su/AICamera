#!/usr/bin/env bash
# Replay a manifest of upright SDR JPEGs through the local Android framing and look engines.
set -euo pipefail
serial=${1:?Usage: replay-framing-looks.sh SERIAL INPUT_DIR NEW_OUTPUT_DIR}
input=$(cd "${2:?missing input directory}" && pwd)
out=${3:?missing output directory}
root=$(cd "$(dirname "$0")/../.." && pwd)
adb=("${AICAMERA_DEVICE_ADB:-$root/scripts/adb.sh}" -s "$serial")
mkdir -p "$(dirname "$out")"
mkdir "$out"
# Only archive the files the manifest names. The input directory can also contain previous results.
archive=$(mktemp)
remote=$("${adb[@]}" shell mktemp /data/local/tmp/framing-XXXXXXXX | tr -d '\r')
stage=files/framing-look-replay
backup="$stage-${remote##*/}"
saved=false
created=false
cleanup() {
    if $created; then "${adb[@]}" shell run-as com.example.ai_camera rm -rf "$stage"; fi
    if $saved; then "${adb[@]}" shell run-as com.example.ai_camera mv "$backup" "$stage"; fi
    "${adb[@]}" shell rm -f "$remote"
    rm -f "$archive"
}
trap cleanup EXIT
python3 - "$input" "$archive" <<'PY'
import hashlib, json, re, sys, tarfile
from pathlib import Path
source, target = map(Path, sys.argv[1:])
rows = json.loads((source / "manifest.json").read_text())
assert rows and len({r["id"] for r in rows}) == len(rows)
with tarfile.open(target, "w") as bundle:
    bundle.add(source / "manifest.json", arcname="manifest.json")
    for row in rows:
        if not re.fullmatch("[a-z0-9_-]+", row["id"]):
            raise ValueError("Invalid photograph ID")
        name = row["id"] + ".jpg"
        photo = source / name
        if hashlib.sha256(photo.read_bytes()).hexdigest() != row["sha256"]:
            raise ValueError("Input digest changed: " + name)
        bundle.add(photo.resolve(strict=True), arcname=name)
PY
for package in com.example.ai_camera com.example.ai_camera.test; do
    apk=$("${adb[@]}" shell pm path "$package" | tr -d '\r' | sed -n 's/^package://p' | head -1)
    "${adb[@]}" shell sha256sum "${apk:?missing APK}" >> "$out/installed.sha256"
done
"${adb[@]}" push "$archive" "$remote" >/dev/null
if "${adb[@]}" shell run-as com.example.ai_camera test -d "$stage"; then
    "${adb[@]}" shell run-as com.example.ai_camera mv "$stage" "$backup"
    saved=true
fi
"${adb[@]}" shell run-as com.example.ai_camera mkdir -p "$stage"
created=true
"${adb[@]}" shell "run-as com.example.ai_camera tar -C $stage -xf - < '$remote'"
"${adb[@]}" shell cmd power wakeup
AICAMERA_SERIAL="$serial" "$root/scripts/run-device-tests.sh" \
    'com.example.ai_camera.camerab.FixedFramingLookReplayTest#testRankAndRenderFixedPhotos' \
    "$out/instrumentation.txt" -e fixedFramingLooks true -e decisionTrace "${AICAMERA_DECISION_TRACE:-false}"
source "$root/tools/cloud_eval/device-files.sh"
pull_archive "$stage/results" "$out"
