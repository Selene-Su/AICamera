#!/usr/bin/env bash
# Explicitly invoked short, controlled A0–A5 sampling. No settings are changed.
set -euo pipefail

usage() {
    cat <<'EOF'
Usage: scripts/run-performance.sh [--serial SERIAL] [--modes A0,A1,A2,A3,A4,A5]
                                  [--warmup SECONDS] [--duration SECONDS]

The diagnostic Debug/Benchmark app must already be installed, with camera
permission granted. The screen must be on and unlocked. The script starts the
app, switches modes and exports each group; default warmup is 20 s and sample
duration is 10 s. Place the device in a fixed scene before running. No logcat
reset, camera capture, screen wake/unlock or settings change is performed.
Output is collected under artifacts/performance/. A separate 15-minute test,
interactive scenarios and presentation tracing are still required.
EOF
}

serial=""
modes=A0,A1,A2,A3,A4,A5
warmup=20
duration=10
while (( $# )); do
    case "$1" in
        --serial|--modes|--warmup|--duration)
            (( $# >= 2 )) || { echo "Missing value for $1" >&2; exit 2; }
            case "$1" in
                --serial) serial=$2 ;;
                --modes) modes=$2 ;;
                --warmup) warmup=$2 ;;
                --duration) duration=$2 ;;
            esac
            shift 2 ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
done
[[ "$warmup" =~ ^[0-9]+$ && "$duration" =~ ^[0-9]+$ ]] || {
    echo 'Warmup and duration must be non-negative integer seconds.' >&2; exit 2;
}
(( ${#warmup} <= 6 && ${#duration} <= 6 )) || { echo 'Duration is too large.' >&2; exit 2; }
warmup=$((10#$warmup))
duration=$((10#$duration))
(( duration > 0 && warmup <= 86400 && duration <= 86400 )) || {
    echo 'Sample duration must be positive; each duration must be at most 86400 seconds.' >&2; exit 2;
}
[[ "$modes" =~ ^A[0-5](,A[0-5])*$ ]] || { echo 'Modes must be a comma-separated list such as A0,A4.' >&2; exit 2; }
IFS=, read -r -a groups <<< "$modes"
command -v python3 >/dev/null || { echo 'python3 is required to validate the exported capture ID.' >&2; exit 2; }
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
adb=("$root/scripts/adb.sh")
if [[ -n "$serial" ]]; then adb+=(-s "$serial"); fi
"${adb[@]}" get-state >/dev/null

check_screen() {
    local policy
    policy="$("${adb[@]}" shell dumpsys window policy | tr -d '\r')" || return 1
    if ! printf '%s\n' "$policy" | python3 -c '
import re, sys
policy = sys.stdin.read()
unlocked = (re.search(r"\bmShowingLockscreen\s*[=:]\s*false\b", policy, re.I) or
            re.search(r"KeyguardServiceDelegate[^\n]*(?:\n[^\n]*){0,15}?\bshowing\s*[=:]\s*false\b", policy, re.I))
locked = (re.search(r"\bmShowingLockscreen\s*[=:]\s*true\b", policy, re.I) or
          re.search(r"KeyguardServiceDelegate[^\n]*(?:\n[^\n]*){0,15}?\bshowing\s*[=:]\s*true\b", policy, re.I))
screen_on = re.search(r"(?:mScreenOnFully\s*[=:]\s*true|(?:mScreenState|screenState)\s*[=:]\s*SCREEN_STATE_ON)\b", policy, re.I)
sys.exit(0 if unlocked and not locked and screen_on else 1)
'; then
        echo 'Screen-on and unlocked state could not both be confirmed from window policy; sampling stopped.' >&2
        return 1
    fi
}

check_foreground() {
    local focus
    focus="$("${adb[@]}" shell dumpsys window | tr -d '\r')" || return 1
    if ! printf '%s\n' "$focus" | grep -E 'mCurrentFocus=.*com\.example\.ai_camera/' >/dev/null; then
        echo 'Camera activity is not the focused window; sampling stopped.' >&2
        return 1
    fi
}

activity=com.example.ai_camera/.MainActivity
launch() {
    local result
    result="$("${adb[@]}" shell am start "$@" -n "$activity" 2>&1)" || { printf '%s\n' "$result" >&2; return 1; }
    printf '%s\n' "$result"
    if [[ "$result" == *'Error:'* || "$result" == *'Exception'* ]]; then return 1; fi
}

diagnostic_broadcast() {
    local result
    result="$("${adb[@]}" shell am broadcast -a com.example.ai_camera.DIAGNOSTIC \
        -p com.example.ai_camera "$@" 2>&1)" || { printf '%s\n' "$result" >&2; return 1; }
    printf '%s\n' "$result"
    if [[ "$result" == *'Error:'* || "$result" == *'Exception'* ||
          "$result" != *'Broadcast completed:'* ]]; then
        echo 'Diagnostic broadcast failed or did not complete.' >&2
        return 1
    fi
}

wait_phase() {
    local label=$1 remaining=$2 step
    while (( remaining > 0 )); do
        step=$remaining
        (( step > 20 )) && step=20
        printf '%s: %s s remaining\n' "$label" "$remaining"
        sleep "$step"
        remaining=$((remaining - step))
    done
}

check_screen
# Launch once; diagnostics use a receiver without pausing the activity.
launch
sleep 2
check_screen
check_foreground
run_id="$(date -u +%Y%m%dT%H%M%S)-$$-$RANDOM"
group_index=0
for mode in "${groups[@]}"; do
    group=${mode#A}
    group_index=$((group_index + 1))
    capture_id="$run_id-$group_index-$mode"
    printf '\n%s: configure; capture ID %s\n' "$mode" "$capture_id"
    check_screen
    check_foreground
    diagnostic_broadcast --es diagnostic_action configure --ei diagnostic_mode "$group"
    wait_phase "$mode warmup" "$warmup"
    check_screen
    check_foreground
    diagnostic_broadcast --es diagnostic_action reset --es diagnostic_capture_id "$capture_id"
    wait_phase "$mode sample" "$duration"
    check_screen
    check_foreground
    diagnostic_broadcast --es diagnostic_action export
    sleep 2
    if [[ -n "$serial" ]]; then
        collection="$("$root/scripts/collect-performance.sh" "$mode" "$serial")"
    else
        collection="$("$root/scripts/collect-performance.sh" "$mode")"
    fi
    printf '%s\n' "$collection"
    output="$(printf '%s\n' "$collection" | sed -n 's/^Saved snapshot to //p' | tail -n 1)"
    [[ -n "$output" && -f "$output/device_profile.json" ]] || { echo 'Collection did not report a profile path.' >&2; exit 1; }
    if ! python3 -c 'import json,sys; p=json.load(open(sys.argv[1], encoding="utf-8")); sys.exit(0 if p.get("session", {}).get("captureId") == sys.argv[2] else 1)' "$output/device_profile.json" "$capture_id"; then
        echo "Capture ID mismatch for $mode; export may be stale. Inspect $output." >&2
        exit 1
    fi
    printf '%s: validated capture ID %s\n' "$mode" "$capture_id"
done
