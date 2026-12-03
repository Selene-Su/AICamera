#!/usr/bin/env bash
# Run after installing a matching debug application and androidTest APK.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
serial="${1:?Supply the serial of an installed debug device}"
output="${2:-$root/artifacts/cloud-eval}"
adb=("$root/scripts/adb.sh" -s "$serial")
mkdir -p "$output"
"${adb[@]}" shell run-as com.example.ai_camera mkdir -p files/cloud-eval
. "$root/tools/cloud_eval/device-files.sh"
push_archive "$root/tools/cloud_eval/samples" .
"${adb[@]}" shell run-as com.example.ai_camera test -s files/cloud-eval/manifest.json
"${adb[@]}" shell cmd power wakeup
"${adb[@]}" shell cmd power set-wakelock acquire SCREEN_BRIGHT_WAKE_LOCK >/dev/null
trap '"${adb[@]}" shell cmd power set-wakelock release SCREEN_BRIGHT_WAKE_LOCK >/dev/null' EXIT
AICAMERA_SERIAL="$serial" "$root/scripts/run-device-tests.sh" \
    'com.example.ai_camera.camerab.CloudBaselineReplayTest#testFixedPhotos' "$output/legacy-instrumentation.txt"
"${adb[@]}" exec-out run-as com.example.ai_camera cat files/cloud-eval/legacy.jsonl > "$output/legacy.jsonl"
python3 - "$output/legacy.jsonl" "$root/tools/cloud_eval/samples/manifest.json" <<'PY'
import json, sys
from pathlib import Path
results = [json.loads(line) for line in Path(sys.argv[1]).read_text().splitlines()]
assert {r["id"] for r in results} == {r["id"] for r in json.loads(Path(sys.argv[2]).read_text())}
assert all(r.get("target_zoom") is not None for r in results), "Check device errors in legacy.jsonl"
PY
