#!/usr/bin/env bash
# Keep compatibility instrumentation foreground on ROMs that freeze background test processes.
set -euo pipefail
if [[ "${AICAMERA_TEST_WATCHDOG_ACTIVE:-0}" != 1 ]]; then
    # Native/vendor calls can stall independently of Java deadlines. Keep the outer
    # watchdog in the host process, with enough time for the explicit 15 minute test.
    exec env AICAMERA_TEST_WATCHDOG_ACTIVE=1 timeout --signal=TERM --kill-after=15s \
        "${AICAMERA_TEST_TIMEOUT_SECONDS:-1200}s" bash "$0" "$@"
fi
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
classes="${1:?Usage: ./scripts/run-device-tests.sh <comma-separated test classes> [output.txt]}"
output="${2:-$root/artifacts/device-tests/$(TZ=Asia/Shanghai date +%Y%m%d-%H%M%S).txt}"
instrument_args=("${@:3}")
mkdir -p "$(dirname -- "$output")"
adb=("${AICAMERA_DEVICE_ADB:-$root/scripts/adb.sh}" -s "${AICAMERA_SERIAL:-8034feb4}")
package=com.example.ai_camera
instrument_process=""
cleanup() {
    local result=$?
    if (( result != 0 )); then
        timeout 8s "${adb[@]}" shell am force-stop "$package" >/dev/null 2>&1 || true
        [[ -z "$instrument_process" ]] || kill "$instrument_process" 2>/dev/null || true
    fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
old_pid="$(timeout 10s "${adb[@]}" shell pidof "$package" 2>/dev/null | tr -d '\r' || true)"
("${adb[@]}" shell am instrument -w -e class "$classes" "${instrument_args[@]}" \
    "$package.test/com.example.ai_camera.ai.runtime.CompatibilityTestRunner" | tee "$output") &
instrument_process=$!
ready=0
for attempt in {1..30}; do
    current_pid="$(timeout 10s "${adb[@]}" shell pidof "$package" 2>/dev/null | tr -d '\r' || true)"
    if [[ -n "$current_pid" && "$current_pid" != "$old_pid" ]]; then
        # The target process already carries the custom Instrumentation instance. Its activity
        # lifecycle callbacks now observe this shell launch without any app background-start rule.
        timeout 20s "${adb[@]}" shell am start -W -n "$package/com.example.ai_camera.ai.runtime.RuntimeBenchmarkActivity" \
            > "$output.foreground.txt"
        ready=1
        break
    fi
    sleep .2
done
if (( !ready )); then
    echo 'Instrumentation process did not start; collected output remains available.' >&2
    timeout 8s "${adb[@]}" shell am force-stop "$package"
    wait "$instrument_process" || true
    exit 1
fi
wait "$instrument_process"
python3 - "$output" <<'PY'
import pathlib, re, sys
text = pathlib.Path(sys.argv[1]).read_text()
assert re.search(r'OK \(\d+ tests?\)', text), 'Device tests failed; inspect instrumentation output'
PY
