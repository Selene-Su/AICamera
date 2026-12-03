#!/usr/bin/env bash
# Compatibility entry point: always reuse the one fixed build container.
set -euo pipefail
script_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
exec "$script_dir/fixed-docker-build.sh" "$@"
