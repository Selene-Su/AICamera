#!/usr/bin/env bash
# Run a local AICamera backend and connect the explicitly selected Android device.
set -euo pipefail

usage() {
    cat <<'EOF'
Usage: ./scripts/cloud-sim.sh DEVICE_SERIAL [--env-file FILE] [--port HOST_PORT]
       [--device-port DEVICE_PORT] [--adb CLIENT --adb-server-port PORT] [--scene-geometry]

Keep this terminal open while using the app or running replay. Ctrl+C stops a
backend started here and removes a reverse mapping created by this session.
Use the exact USB phone or emulator serial from ./scripts/adb.sh devices.
An existing healthy backend or matching mapping can be reused.
Host and device HTTP ports default to 8787. AICAMERA_DEVICE_ADB can select an
existing ADB wrapper. A custom ADB server must already be listening on localhost.
The default Python is ~/.local/share/aicamera/cloud-venv/bin/python when available,
then python3. Override with AICAMERA_SERVER_PYTHON. For a new backend, provide
DASHSCOPE_API_KEY or an env file (default ~/.config/aicamera/cloud-dev.env).
EOF
}

die() { echo "$*" >&2; exit 1; }
[[ ${1:-} != --help && ${1:-} != -h ]] || { usage; exit 0; }
serial=${1:-}
[[ $serial =~ ^[[:alnum:]][[:alnum:]_.:-]*$ ]] || { usage >&2; exit 2; }
shift
root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
adb_client=${AICAMERA_DEVICE_ADB:-$root/scripts/adb.sh}
host_port=8787
device_port=8787
adb_port=
env_file=
server_args=()
while (( $# )); do
    case "$1" in
        --scene-geometry) server_args+=(--scene-geometry); shift; continue ;;
        --help|-h) usage; exit 0 ;;
        --env-file|--port|--device-port|--adb|--adb-server-port)
            [[ -n ${2:-} ]] || die "Missing value for $1" ;;
        *) die "Unknown argument $1" ;;
    esac
    case "$1" in
        --env-file) env_file=$2 ;;
        --port) host_port=$2 ;;
        --device-port) device_port=$2 ;;
        --adb) adb_client=$2 ;;
        --adb-server-port) adb_port=$2 ;;
    esac
    shift 2
done
for port in "$host_port" "$device_port" ${adb_port:+"$adb_port"}; do
    [[ $port =~ ^[1-9][0-9]{0,4}$ ]] && (( port <= 65535 )) || die "Invalid TCP port $port"
done

adb_cmd=(bash "$root/scripts/host-exec.sh" "$adb_client")
if [[ -n $adb_port ]]; then
    [[ $adb_client != "$root/scripts/adb.sh" ]] || die 'Use --adb with a raw adb client for --adb-server-port.'
    client_version="$("${adb_cmd[@]}" version | tr -d '\r' | sed -n 's/^Android Debug Bridge version 1\.0\.//p')"
    python3 - "$adb_port" "$client_version" <<'PY'
import socket, sys
try:
    with socket.create_connection(("127.0.0.1", int(sys.argv[1])), timeout=3) as sock:
        sock.sendall(b"000chost:version")
        response = sock.makefile("rb").read(12)
    if response[:8] != b"OKAY0004" or int(response[8:], 16) != int(sys.argv[2]):
        sys.exit("ADB protocol mismatch. Select the client matching this running server.")
except (OSError, ValueError) as exc:
    sys.exit(f"Cannot inspect the selected ADB server: {exc}")
PY
    adb_cmd+=(-P "$adb_port")
fi
adb_cmd+=(-s "$serial")
adb() { "${adb_cmd[@]}" "$@"; }
[[ $(adb get-state | tr -d '\r\n') == device ]] || die "Device $serial is unavailable."

healthy_json() {
    python3 -c '
import json, sys
try:
    reply = json.load(sys.stdin)
    healthy = reply.get("status") == "ok" and reply.get("model") == "qwen3-vl-plus"
except (ValueError, AttributeError):
    healthy = False
sys.exit(0 if healthy else 1)
'
}
health() {
    curl --noproxy '*' --connect-timeout 1 --max-time 2 --fail --silent "http://127.0.0.1:$host_port/health" |
        healthy_json
}
mapping() { adb reverse --list | tr -d '\r' | awk -v dev="tcp:$device_port" '$2 == dev {print $3}'; }
server_pid=
own_mapping=0
cleanup() {
    if (( own_mapping )) && [[ $(mapping 2>/dev/null || :) == "tcp:$host_port" ]]; then
        adb reverse --remove "tcp:$device_port" >/dev/null || :
    fi
    if [[ -n $server_pid ]]; then kill "$server_pid" 2>/dev/null || :; wait "$server_pid" 2>/dev/null || :; fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
if health >/dev/null 2>&1; then
    echo "Reusing the backend on 127.0.0.1:$host_port"
else
    python_bin=${AICAMERA_SERVER_PYTHON:-$HOME/.local/share/aicamera/cloud-venv/bin/python}
    if [[ ! -x $python_bin && -z ${AICAMERA_SERVER_PYTHON:-} ]]; then python_bin=python3; fi
    (
        if [[ -n $env_file || -z ${DASHSCOPE_API_KEY:-} ]]; then
            env_file=${env_file:-$HOME/.config/aicamera/cloud-dev.env}
            [[ -r $env_file ]] || die "Provide DASHSCOPE_API_KEY or a readable env file with --env-file."
            set -a
            . "$env_file"
            set +a
        fi
        cd "$root"
        exec "$python_bin" -u -m server --host 127.0.0.1 --port "$host_port" "${server_args[@]}"
    ) &
    server_pid=$!
    for _ in {1..40}; do
        kill -0 "$server_pid" 2>/dev/null || die 'Backend exited during startup.'
        if health >/dev/null 2>&1; then break; fi
        sleep .25
    done
    health >/dev/null 2>&1 || die "Backend did not become healthy on 127.0.0.1:$host_port"
fi
target=$(mapping)
if [[ -z $target ]]; then
    adb reverse --no-rebind "tcp:$device_port" "tcp:$host_port" >/dev/null
    own_mapping=1
elif [[ $target != "tcp:$host_port" ]]; then
    die "Device port $device_port already maps to $target."
fi
reply=$(adb shell "(printf 'GET /health HTTP/1.0\r\nHost: localhost\r\n\r\n'; sleep 1) | timeout 6 toybox nc 127.0.0.1 $device_port" | tr -d '\r')
if [[ ${reply%%$'\n'*} != HTTP/1.*' 200 '* ]] || ! healthy_json <<<"${reply#*$'\n\n'}"; then
    die "Device health check failed through $serial tcp:$device_port -> host tcp:$host_port"
fi
echo "$serial can reach qwen3-vl-plus backend at http://127.0.0.1:$device_port (host port $host_port). Ctrl+C to disconnect."
if [[ -n $server_pid ]]; then wait "$server_pid"; else while :; do sleep 1; done; fi
