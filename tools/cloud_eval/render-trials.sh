#!/usr/bin/env bash
# Export actual Android filter candidate pixels for the completed static plans.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
serial="${1:?Supply the serial of an installed debug device}"
output="${2:-$root/artifacts/cloud-eval}"
adb=("${AICAMERA_DEVICE_ADB:-$root/scripts/adb.sh}" -s "$serial")
. "$root/tools/cloud_eval/device-files.sh"
"${adb[@]}" shell run-as com.example.ai_camera mkdir -p files/cloud-eval
push_archive "$root/tools/cloud_eval/samples" .
push_archive "$output" plan
"${adb[@]}" shell cmd power wakeup
"${adb[@]}" shell cmd power set-wakelock acquire SCREEN_BRIGHT_WAKE_LOCK >/dev/null
trap '"${adb[@]}" shell cmd power set-wakelock release SCREEN_BRIGHT_WAKE_LOCK >/dev/null' EXIT
AICAMERA_SERIAL="$serial" "$root/scripts/run-device-tests.sh" \
    'com.example.ai_camera.cloud.StaticFilterReplayTest#testExportDeviceRenderedTrials' "$output/filter-instrumentation.txt"
mkdir -p "$output/trials"
pull_archive files/cloud-eval/trials "$output/trials"
