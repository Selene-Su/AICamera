#!/usr/bin/env bash
# Install the provider configuration in the personal Debug app's private data.
set -euo pipefail
serial=${1:?Usage: provision-personal-cloud.sh SERIAL [env-file]}
env_file=${2:-$HOME/.config/aicamera/cloud-dev.env}
if [[ -n ${2:-} || -z ${DASHSCOPE_API_KEY:-} ]]; then
    set -a
    . "$env_file"
    set +a
fi
root="$(cd "$(dirname "$0")/.." && pwd -P)"
adb=("${AICAMERA_DEVICE_ADB:-$root/scripts/adb.sh}" -s "$serial")
python3 - <<'PY' | "${adb[@]}" shell -T 'run-as com.example.ai_camera sh -c '\''umask 077; mkdir -p no_backup && cfg=$(mktemp no_backup/.cloud.XXXXXX) && cat > "$cfg" && test -s "$cfg" && mv "$cfg" no_backup/personal-cloud.json'\'''
import json
import os
from urllib.parse import urlsplit

base = os.getenv("DASHSCOPE_BASE_URL", "https://dashscope.aliyuncs.com/compatible-mode/v1")
key = os.environ["DASHSCOPE_API_KEY"].strip()
if not key or urlsplit(base).scheme != "https" or not urlsplit(base).hostname:
    raise SystemExit("Expected a provider key and an HTTPS model endpoint")
print(json.dumps({"key": key, "base_url": base}))
PY
