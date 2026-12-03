#!/usr/bin/env bash
# WSL can lose its binfmt entry while its existing interop socket remains usable.
# Invoke the same host program without changing binfmt, ADB, or Docker services.
set -euo pipefail
program="${1:?host executable is required}"
shift
if [[ "$program" == *.exe && -x /init && ! -e /proc/sys/fs/binfmt_misc/WSLInterop ]]; then
    exec /init "$program" "${program##*/}" "$@"
fi
exec "$program" "$@"
