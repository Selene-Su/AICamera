#!/usr/bin/env bash
set -euo pipefail

cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.."
mkdir -p build
AICAMERA_REPORT_UID="$(id -u)" AICAMERA_REPORT_GID="$(id -g)" \
    docker compose run --build --rm --no-deps -T latex bash scripts/report-tools.sh build
