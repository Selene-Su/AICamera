#!/usr/bin/env bash
# Collect a read-only snapshot. Start the app and exercise one A0–A5 scene first.
set -euo pipefail

usage() {
    cat <<'EOF'
Usage: scripts/collect-performance.sh MODE [SERIAL]
  MODE is A0, A1, A2, A3, A4 or A5. SERIAL is required if multiple devices exist.

Writes artifacts/performance/<timestamp>-<mode>/ with device/profile evidence,
filtered diagnostic logs and gfxinfo. This does not install, launch, reset logcat,
change phone settings, or measure presentation latency by itself.
EOF
}
case "${1:-}" in A0|A1|A2|A3|A4|A5) mode="$1" ;; -h|--help) usage; exit 0 ;; *) usage >&2; exit 2 ;; esac
if (( $# > 2 )); then usage >&2; exit 2; fi
project_root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
adb_cmd=("$project_root/scripts/adb.sh")
adb_args=()
if [[ -n "${2:-}" ]]; then adb_args=(-s "$2"); fi
"${adb_cmd[@]}" "${adb_args[@]}" get-state >/dev/null
output="$project_root/artifacts/performance/$(TZ=Asia/Shanghai date +%Y%m%d-%H%M%S)-$mode-$$"
mkdir -p "$output"
printf '%s\n' "$mode" > "$output/mode.txt"
printf 'UTC collection time: %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" > "$output/collection.txt"
if revision="$(git -C "$project_root" rev-parse HEAD 2>/dev/null)"; then
    printf 'Source revision: %s\n' "$revision" >> "$output/collection.txt"
else
    printf 'Source revision: 待测（工作区无可读取的 Git 元数据）\n' >> "$output/collection.txt"
fi
if command -v sha256sum >/dev/null; then
    sha256sum "$project_root/app/src/main/assets/models/yolo26s_w8a32.tflite" > "$output/model.sha256"
fi
# Keep raw output and errors: unsupported commands are evidence, not zero values.
capture() {
    local name="$1"; shift
    if ! "${adb_cmd[@]}" "${adb_args[@]}" "$@" > "$output/$name" 2> "$output/$name.stderr"; then
        printf 'Command failed; see %s.stderr\n' "$name" >> "$output/collection.txt"
    fi
}
capture device-properties.txt shell getprop
capture battery.txt shell dumpsys battery
capture power.txt shell dumpsys power
capture meminfo.txt shell dumpsys meminfo com.example.ai_camera
capture gfxinfo.txt shell dumpsys gfxinfo com.example.ai_camera framestats
capture display.txt shell dumpsys display
capture camera.txt shell dumpsys media.camera
capture diagnostic-log.txt logcat -d -v threadtime -s AICamera:I MediaPipeDetector:W '*:S'
capture device_profile.json shell cat /sdcard/Android/data/com.example.ai_camera/files/diagnostics/device_profile.json
capture pipeline_baseline.csv shell cat /sdcard/Android/data/com.example.ai_camera/files/diagnostics/pipeline_baseline.csv
incomplete=0
if [[ ! -s "$output/device_profile.json" ]]; then
    printf 'App device profile unavailable; verify diagnostic build and app storage access.\n' >> "$output/collection.txt"
    incomplete=1
fi
if [[ ! -s "$output/pipeline_baseline.csv" ]]; then
    printf 'Pipeline CSV unavailable; export it in the app before collection.\n' >> "$output/collection.txt"
    incomplete=1
fi
if [[ $incomplete == 0 ]] && command -v python3 >/dev/null; then
    if ! python3 - "$output/device_profile.json" "$mode" "$output/pipeline_baseline.csv" <<'PY'
import csv, hashlib, json, sys
from pathlib import Path
profile = json.loads(Path(sys.argv[1]).read_text(encoding='utf-8-sig'))
session = profile.get('session', {})
if session.get('mode') != sys.argv[2]:
    sys.exit('Profile mode does not match the requested group.')
data = Path(sys.argv[3]).read_bytes()
# adb.exe shell output uses CRLF on Windows; restore the app's UTF-8 CSV bytes.
data = data.replace(b'\r\n', b'\n')
expected_hash = session.get('pipelineSha256')
if expected_hash and hashlib.sha256(data).hexdigest() != expected_hash:
    sys.exit('Profile and pipeline CSV do not belong to the same complete export.')
Path(sys.argv[3]).write_bytes(data)
reader = csv.DictReader(data.decode('utf-8-sig').splitlines())
if reader.fieldnames != ['frame_id', 'stage', 'app_monotonic_ns', 'detail']:
    sys.exit('Pipeline CSV header is invalid.')
stages = {row['stage'] for row in reader}
mode = session['mode']
if session.get('aiEnabled') is False or session.get('demoScenario', 0) != 0:
    sys.exit('Comparison requires AI enabled and the real camera, not a demo scenario.')
required = {'A0': set(), 'A1': {'analysis_arrival'},
            'A2': {'conversion_end', 'image_wrap_end'},
            'A3': {'inference_end'}, 'A4': {'inference_end', 'overlay_on_draw'},
            'A5': {'tracker_update', 'fusion_end', 'overlay_on_draw'}}[mode]
if not required.issubset(stages):
    sys.exit('Insufficient stage samples for ' + mode + ': ' + ','.join(sorted(required - stages)))
PY
    then
        printf 'Profile, group, or CSV validation failed.\n' >> "$output/collection.txt"
        incomplete=1
    fi
elif [[ $incomplete == 0 ]]; then
    printf 'python3 unavailable; manually verify profile mode before using these data.\n' >> "$output/collection.txt"
fi
printf 'Saved snapshot to %s\n' "$output"
if (( incomplete )); then
    printf 'Collection is incomplete; inspect %s/collection.txt.\n' "$output" >&2
    exit 1
fi
