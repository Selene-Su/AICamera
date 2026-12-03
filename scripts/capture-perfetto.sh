#!/usr/bin/env bash
# Capture a bounded trace with the existing ADB client; never changes ADB servers.
set -euo pipefail

usage() {
    cat <<'EOF'
Usage: bash scripts/capture-perfetto.sh OUTPUT_DIR [SECONDS] [SERIAL]

OUTPUT_DIR must not already exist. SECONDS defaults to 10 and must be 10..60.
SERIAL selects a device when multiple devices are present. Start the app,
unlock the screen and set up the scene before capturing. The resulting directory
contains the trace, exact config, device data-source query and capture log.

Trace data sources and individual tracks may be unavailable on a device;
nonempty output alone does not prove coverage. Android FrameTimeline requires
Android 12+ and may not cover every preview surface. An app onDraw call is not
proof of display presentation; inspect actual FrameTimeline coverage separately.
The trace is also retained on the device for manual cleanup if desired.
EOF
}
case "${1:-}" in -h|--help) usage; exit 0 ;; '' ) usage >&2; exit 2 ;; esac
if (( $# > 3 )); then usage >&2; exit 2; fi
output=$1
seconds=${2:-10}
serial=${3:-}
[[ "$seconds" =~ ^[0-9]{1,2}$ ]] || { echo 'SECONDS must be an integer from 10 to 60.' >&2; exit 2; }
seconds=$((10#$seconds))
(( seconds >= 10 && seconds <= 60 )) || { echo 'SECONDS must be from 10 to 60.' >&2; exit 2; }

root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
template="$root/scripts/perfetto-camera.pbtx"
adb_cmd=("$root/scripts/adb.sh")
if [[ -n "$serial" ]]; then adb_cmd+=(-s "$serial"); fi
[[ -f "$template" ]] || { echo 'Missing Perfetto config template.' >&2; exit 2; }
[[ "$(grep -c '^duration_ms: 10000$' "$template")" == 1 ]] || { echo 'Unexpected config duration template.' >&2; exit 2; }
mkdir -- "$output" || { echo 'Create a new output directory; do not overwrite an earlier capture.' >&2; exit 2; }
sed "s/^duration_ms: 10000$/duration_ms: $((seconds * 1000))/" "$template" > "$output/config.pbtx"
run_id="$(date -u +%Y%m%dT%H%M%SZ)-$$"
remote="/data/misc/perfetto-traces/aicamera-$run_id.perfetto-trace"
{
    printf 'started_utc=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    printf 'requested_duration_seconds=%s\n' "$seconds"
    printf 'remote_trace=%s\n' "$remote"
    printf 'onDraw is an application draw callback, not proof of display presentation.\n'
    printf 'A nonempty trace does not prove that every requested data source or preview surface was captured.\n'
} > "$output/capture.txt"

# Query is supporting evidence only: a listed source might still have no data.
if "${adb_cmd[@]}" shell perfetto --query > "$output/perfetto-query.txt" 2> "$output/perfetto-query.stderr"; then
    printf 'query_exit=0\n' >> "$output/capture.txt"
else
    status=$?
    printf 'query_exit=%s\n' "$status" >> "$output/capture.txt"
    echo 'Warning: Perfetto data-source query failed; inspect perfetto-query.stderr.' >&2
fi

printf 'Capturing %s seconds; perform the planned camera operation now.\n' "$seconds"
if ! "${adb_cmd[@]}" shell perfetto -c - --txt -o "$remote" < "$output/config.pbtx" > "$output/perfetto-stdout.txt" 2> "$output/perfetto-stderr.txt"; then
    printf 'capture_status=failed\n' >> "$output/capture.txt"
    echo 'Perfetto capture failed; inspect perfetto-stderr.txt.' >&2
    exit 1
fi
printf 'finished_utc=%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" >> "$output/capture.txt"
# exec-out keeps the trace binary out of an interactive shell/PTY.
if ! "${adb_cmd[@]}" exec-out cat "$remote" > "$output/session_trace.perfetto-trace" 2> "$output/trace-read.stderr"; then
    printf 'trace_read_status=failed\n' >> "$output/capture.txt"
    echo 'Could not read the device trace; inspect trace-read.stderr.' >&2
    exit 1
fi
if [[ ! -s "$output/session_trace.perfetto-trace" ]]; then
    printf 'trace_read_status=empty\n' >> "$output/capture.txt"
    echo 'The trace is empty; no capture has been verified.' >&2
    exit 1
fi
printf 'trace_read_status=nonempty\n' >> "$output/capture.txt"
printf 'Saved trace and query in %s. Inspect source and FrameTimeline coverage.\n' "$output"
