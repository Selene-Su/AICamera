#!/usr/bin/env bash
# Camera-independent visual-model compatibility/latency proof on the connected device.
set -euo pipefail
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
build="${1:?Usage: ./scripts/benchmark-models.sh artifacts/fixed-docker/<run>}"
serial="${AICAMERA_SERIAL:-8034feb4}"
adb=("$root/scripts/adb.sh" -s "$serial")
[[ -s "$build/app-debug.apk" && -s "$build/app-debug-androidTest.apk" ]] || {
    echo 'Both Debug and instrumented-test APKs are required.' >&2; exit 2;
}
output="$root/artifacts/runtime-benchmark/$(TZ=Asia/Shanghai date +%Y%m%d-%H%M%S)"
mkdir -p "$output"
capture_process_logs() {
    "${adb[@]}" logcat -d -v threadtime | python3 -c '
import re, sys
lines = sys.stdin.read().splitlines()
pattern = re.compile(r"^\S+\s+\S+\s+(\d+)\s+\d+\s+[VDIWEFS]\s")
markers = [pattern.match(line).group(1) for line in lines
           if "AICameraBenchmark" in line and "BENCHMARK_BEGIN" in line and pattern.match(line)]
if markers:
    pid = markers[-1]
    for line in lines:
        match = pattern.match(line)
        if match and match.group(1) == pid:
            print(line)
else:
    for line in lines:
        if "com.example.ai_camera" in line:
            print(line)
'
}
"${adb[@]}" shell getprop > "$output/device-properties.txt"
"${adb[@]}" shell dumpsys battery > "$output/battery-before.txt"
if [[ "${AICAMERA_BENCHMARK_SKIP_INSTALL:-0}" != 1 ]]; then
    "${adb[@]}" install -r "$build/app-debug.apk" > "$output/install-app.txt"
    "${adb[@]}" install -r -t "$build/app-debug-androidTest.apk" > "$output/install-tests.txt"
fi
set +e
AICAMERA_TEST_TIMEOUT_SECONDS=300 "$root/scripts/run-device-tests.sh" \
    com.example.ai_camera.ai.runtime.ModelRuntimeBenchmarkInstrumentedTest "$output/instrumentation.txt"
set -e
capture_process_logs > "$output/logcat.txt"
"${adb[@]}" exec-out run-as com.example.ai_camera cat files/runtime-benchmark-v040.json > "$output/benchmark.json" || true
"${adb[@]}" exec-out run-as com.example.ai_camera cat files/runtime-benchmark-v040-partial.json > "$output/benchmark-partial.json" || true
for model in mobilenet_v3_small_embedding_v1 nima_mobilenet_ava_v1 places365_resnet18_v1 adaptive_3dlut_fivek_srgb_v1; do
    for backend in CPU GPU QNN_HTP; do
        "${adb[@]}" exec-out run-as com.example.ai_camera cat "files/runtime-$model-$backend.log" > "$output/$model-$backend.log" || true
    done
done
capture_process_logs > "$output/logcat.txt"
"${adb[@]}" shell dumpsys battery > "$output/battery-after.txt"
python3 - "$output" <<'PY'
import json, pathlib, sys
output = pathlib.Path(sys.argv[1])
report = json.loads((output / 'benchmark.json').read_text())
assert 'OK (1 test)' in (output / 'instrumentation.txt').read_text(), 'Instrumentation did not pass'
for row in report['results']:
    print(row['modelId'], row['requestedBackend'],
          'P50/P95', row.get('p50Ms'), row.get('p95Ms'),
          'eligible', row.get('eligibleForDefault', False), row.get('failure', ''))
print('Evidence:', output)
PY
