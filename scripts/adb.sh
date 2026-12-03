#!/usr/bin/env bash
# Use the existing host ADB service; never silently replace an incompatible server.
set -euo pipefail
if [[ -n "${AICAMERA_ADB:-}" ]]; then
    adb_bin="$AICAMERA_ADB"
elif [[ -x /mnt/d/AndroidTools/adb-legacy/platform-tools/adb.exe ]]; then
    adb_bin=/mnt/d/AndroidTools/adb-legacy/platform-tools/adb.exe
elif command -v adb >/dev/null; then
    adb_bin="$(command -v adb)"
else
    echo 'No host ADB found. Set AICAMERA_ADB to a compatible executable.' >&2
    exit 2
fi
[[ -x "$adb_bin" ]] || { echo "ADB is not executable: $adb_bin" >&2; exit 2; }
script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
host_exec="$script_dir/host-exec.sh"
client_version="$(bash "$host_exec" "$adb_bin" version)"
client_protocol="$(printf '%s' "$client_version" | sed -nE 's/.*Android Debug Bridge version 1\.0\.([0-9]+).*/\1/p' | tr -d '\r')"
[[ -n "$client_protocol" ]] || { echo 'Cannot determine ADB client protocol.' >&2; exit 2; }
if [[ -n "${ADB_SERVER_SOCKET:-}" || "${ANDROID_ADB_SERVER_PORT:-5037}" != 5037 ]]; then
    echo 'Use the existing localhost:5037 service without a custom ADB server environment.' >&2
    exit 2
fi
args=("$@")
for (( opt=0; opt<${#args[@]}; opt++ )); do
    case "${args[opt]}" in
        -s|-t) opt=$((opt + 1)) ;;
        -d|-e) ;;
        -H*|-P*|-L*|-a) echo 'Custom ADB server arguments are unsupported; use localhost:5037.' >&2; exit 2 ;;
        *) break ;;
    esac
done
native_protocol() {
command -v python3 >/dev/null || { echo 'python3 is required for the read-only ADB server check.' >&2; exit 2; }
python3 - <<'PY'
import socket, sys
try:
    sock = socket.create_connection(('127.0.0.1', 5037), timeout=2)
except ConnectionRefusedError:
    # No service is running; the pinned client may start its own service.
    sys.exit(0)
except OSError as error:
    sys.exit(f'Cannot inspect ADB service: {error}')
with sock:
    sock.sendall(b'000chost:version')
    response = b''
    while len(response) < 12:
        part = sock.recv(12 - len(response))
        if not part:
            break
        response += part
if not response.startswith(b'OKAY0004') or len(response) != 12:
    sys.exit(f'Unexpected ADB service handshake: {response!r}')
server = int(response[8:], 16)
print(server)
PY
}
if [[ "$adb_bin" == *.exe ]]; then
    command -v powershell.exe >/dev/null || { echo 'Windows PowerShell is required to inspect the Windows ADB service.' >&2; exit 2; }
    # Run the read-only handshake inline; UNC paths can be classified as remote scripts.
    server_check="$(cat "$script_dir/check-adb-server.ps1")"
    server_protocol="$(bash "$host_exec" "$(command -v powershell.exe)" -NoProfile -NonInteractive -Command "& { $server_check } -ReportProtocol" | tr -d '\r')"
    if [[ -z "${AICAMERA_ADB:-}" && -n "$server_protocol" && "$server_protocol" != "$client_protocol" ]]; then
        # When Android Studio starts its emulator, its existing host service may use a different protocol.
        for candidate in "$(command -v adb || true)" "$HOME/.local/share/aicamera/platform-tools/adb" /mnt/d/AndroidTools/adb-36/platform-tools/adb.exe; do
            [[ -x "$candidate" ]] || continue
            version="$(bash "$host_exec" "$candidate" version | tr -d '\r')"
            [[ "$version" == "Android Debug Bridge version 1.0.$server_protocol"$'\n'* ]] || continue
            if [[ "$candidate" != *.exe && "$(native_protocol)" != "$server_protocol" ]]; then continue; fi
            adb_bin="$candidate"
            client_protocol="$server_protocol"
            break
        done
    fi
else
    server_protocol="$(native_protocol)"
fi
if [[ -n "$server_protocol" && "$server_protocol" != "$client_protocol" ]]; then
    echo "ADB server uses protocol $server_protocol, client uses $client_protocol. Set AICAMERA_ADB to a matching client." >&2
    exit 2
fi

# Windows executables need Windows paths for local transfer/install arguments.
if [[ "$adb_bin" == *.exe ]]; then
    command_index=0
    while (( command_index < ${#args[@]} )); do
        case "${args[command_index]}" in
            -s|-t) command_index=$((command_index + 2)) ;;
            -d|-e) command_index=$((command_index + 1)) ;;
            *) break ;;
        esac
    done
    command_name="${args[command_index]:-}"
    for (( index=command_index+1; index<${#args[@]}; index++ )); do
        case "$command_name" in
            install|install-multiple|install-multi-package)
                if [[ -f "${args[index]}" ]]; then args[index]="$(wslpath -w "${args[index]}")"; fi ;;
            push)
                if (( index == command_index+1 )) && [[ -e "${args[index]}" ]]; then args[index]="$(wslpath -w "${args[index]}")"; fi ;;
            pull)
                if (( index == command_index+2 )); then args[index]="$(wslpath -w "${args[index]}")"; fi ;;
        esac
    done
fi
exec bash "$host_exec" "$adb_bin" "${args[@]}"
