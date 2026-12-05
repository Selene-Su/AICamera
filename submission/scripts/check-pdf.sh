#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
if [[ ! -s build/main.pdf ]]; then
    echo '未找到 build/main.pdf，请先运行 ./scripts/build.sh。' >&2
    exit 1
fi
AICAMERA_REPORT_UID="$(id -u)" AICAMERA_REPORT_GID="$(id -g)" \
    docker compose run --rm --no-deps -T latex bash scripts/report-tools.sh check
