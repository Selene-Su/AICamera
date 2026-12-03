#!/usr/bin/env bash
# Camera-free, fixed-input device checks. Long stress is explicit and never described as live-view acceptance.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
if (( $# < 1 )); then
    echo 'Usage: run-device-compatibility.sh BUILD_DIRECTORY [--stress] [--serial SERIAL] [--test-apk APK]' >&2
    exit 2
fi
build="$1"; shift
stress=0
test_apk="$build/app-debug-androidTest.apk"
serial="${ANDROID_SERIAL:-8034feb4}"
while (( $# )); do
    case "$1" in
        --stress) stress=1; shift ;;
        --serial) serial="${2:?serial is required}"; shift 2 ;;
        --test-apk) test_apk="${2:?test APK is required}"; shift 2 ;;
        *) echo "Unknown argument: $1" >&2; exit 2 ;;
    esac
done
[[ -s "$build/app-debug.apk" && -s "$test_apk" ]] || {
    echo 'Build directory must contain passing Debug and instrumented test APKs.' >&2; exit 2;
}
output="$root/artifacts/0.4.0/compatibility/$(TZ=Asia/Shanghai date +%Y%m%d-%H%M%S)"
mkdir -p "$output"
adb_command() { "$root/scripts/adb.sh" -s "$serial" "$@"; }
adb_command install -r "$build/app-debug.apk" > "$output/install-app.txt"
adb_command install -r -t "$test_apk" > "$output/install-tests.txt"
classes=(
    com.example.ai_camera.filter.render.GpuLutInstrumentedTest
    com.example.ai_camera.ui.FilterRecommendationTrayInstrumentedTest
    com.example.ai_camera.intelligence.AdaptiveLutInstrumentedTest
    com.example.ai_camera.tracking.VisualTrackerInstrumentedTest
    com.example.ai_camera.tracking.MlKitStreamBaselineInstrumentedTest
    com.example.ai_camera.ui.CameraScreenLayoutInstrumentedTest
    com.example.ai_camera.camera.PhotoStoreInstrumentedTest
    com.example.ai_camera.filter.render.FilterRenderInstrumentedTest
    com.example.ai_camera.filter.recommendation.SceneFeatureExtractorInstrumentedTest
    com.example.ai_camera.ai.runtime.DetectorCompatibilityInstrumentedTest
)
if (( stress )); then classes=(com.example.ai_camera.intelligence.PhotographyCompatibilityInstrumentedTest); fi
class_list="$(IFS=,; echo "${classes[*]}")"
set +e
AICAMERA_SERIAL="$serial" "$root/scripts/run-device-tests.sh" "$class_list" "$output/instrumentation.txt"
status=$?
set -e
for report in gpu-lut-compatibility.json adaptive-lut-parity.json visual-tracker-v040.json \
    mlkit-stream-baseline-v040.json yolo26s-compatibility.json photography-15min-compatibility.json; do
    if ! adb_command exec-out run-as com.example.ai_camera cat "files/$report" > "$output/$report" 2>/dev/null; then
        rm -f "$output/$report"
    fi
done
echo "Device evidence: $output"
if (( status != 0 )) || ! tr -d '\r' < "$output/instrumentation.txt" | rg -q '^OK \([0-9]+ tests?\)'; then
    echo 'Instrumented checks did not report a passing JUnit result.' >&2
    exit 1
fi
