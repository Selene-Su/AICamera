#!/usr/bin/env bash
# Run a production CameraX flow against the caller's installed APK and collect its real outputs.
set -euo pipefail
if (( $# < 3 )); then
  echo "Usage: bash tools/cloud_eval/live-evidence.sh SERIAL device|cloud|cloud-early OUTPUT [instrumentation arguments]" >&2
  exit 2
fi
serial=$1; stage=$2; out=$3; shift 3
case "$stage" in
  device) test=testRealRearCameraAiAndSingleShot; report=camera-b-live.json ;;
  cloud) test=testCloudRearCameraAiAndSingleShot; report=cloud-camera-live.json ;;
  cloud-early) test=testCloudShutterDuringPlanning; report=cloud-camera-early-shutter.json ;;
  *) echo "Unknown mode: $stage" >&2; exit 2 ;;
esac
mkdir "$out"
adb=(./scripts/adb.sh -s "$serial")
package=com.example.ai_camera
screens="files/dual-mode-ui/$stage"
# These are instrument outputs. Clear the previous run before asking the runner to publish again.
"${adb[@]}" shell run-as "$package" rm -rf "$screens" "files/$report"
set +e
AICAMERA_SERIAL="$serial" AICAMERA_TEST_TIMEOUT_SECONDS="${AICAMERA_TEST_TIMEOUT_SECONDS:-340}" \
  ./scripts/run-device-tests.sh "com.example.ai_camera.camerab.LiveCameraBFlowInstrumentedTest#$test" \
  "$out/instrumentation.txt" -e captureUi "${AICAMERA_CAPTURE_UI:-true}" "$@"
result=$?
set -e
if [[ "${AICAMERA_CAPTURE_UI:-true}" == false ]]; then
  if "${adb[@]}" shell run-as "$package" test -f "$screens/pipeline.csv"; then
    "${adb[@]}" exec-out run-as "$package" cat "$screens/pipeline.csv" > "$out/pipeline.csv"
    digest=$("${adb[@]}" shell run-as "$package" sha256sum "$screens/pipeline.csv" | cut -d ' ' -f 1)
    [[ "$digest" == "$(sha256sum "$out/pipeline.csv" | cut -d ' ' -f 1)" ]]
  fi
elif "${adb[@]}" shell run-as "$package" test -d "$screens"; then
  staging=$(mktemp "$out/.screen-download-XXXXXXXX")
  archive="/data/local/tmp/aicamera-${staging##*/}.tar"
  if [[ -n "${AICAMERA_ADB:-}" && "$AICAMERA_ADB" != *.exe ]] &&
      timeout 25 "${adb[@]}" exec-out run-as "$package" tar -C "$screens" -cf - . > "$staging" &&
      tar -tf "$staging" > /dev/null; then
    : # Native ADB supports direct binary streaming.
  else
    # Legacy Windows ADB can truncate a large stdout stream. Use its file transfer protocol.
    trap 'timeout 8 "${adb[@]}" shell rm -f "$archive" > /dev/null 2>&1 || true' EXIT
    timeout 20 "${adb[@]}" shell "set -C; run-as $package tar -C $screens -cf - . > '$archive'"
    timeout 30 "${adb[@]}" pull "$archive" "$staging" > /dev/null
    digest=$("${adb[@]}" shell sha256sum "$archive" | cut -d ' ' -f 1)
    [[ "$digest" == "$(sha256sum "$staging" | cut -d ' ' -f 1)" ]]
  fi
  tar -tf "$staging" > /dev/null
  tar -xf "$staging" -C "$out"
  rm "$staging"
fi
if "${adb[@]}" shell run-as "$package" test -f "files/$report"; then
  "${adb[@]}" exec-out run-as "$package" cat "files/$report" > "$out/report.json"
  while IFS= read -r photo; do
    "${adb[@]}" pull "/sdcard/Pictures/AICamera/$photo" "$out/$photo" < /dev/null > /dev/null
  done < <(python3 - "$out/report.json" <<'PY'
import json, pathlib, sys
for name in json.loads(pathlib.Path(sys.argv[1]).read_text())["publishedAtEnd"]:
    if pathlib.PurePath(name).name != name: raise ValueError("Invalid photo name")
    print(name)
PY
  )
fi
exit "$result"
