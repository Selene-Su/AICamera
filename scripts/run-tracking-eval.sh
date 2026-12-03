#!/usr/bin/env bash
set -euo pipefail
root="$(cd -- "$(dirname -- "$0")/.." && pwd -P)"
entry=run.py
case "${1:-}" in
    fixtures) entry=fixtures.py; shift ;;
    photo-motion) entry=photo_motion.py; shift ;;
    camera-video) entry=camera_video.py; shift ;;
    score) entry=evaluate.py; shift ;;
    overview) entry=overview.py; shift ;;
    -h|--help)
        cat <<'USAGE'
Agent replay commands (run a command with --help for its options):
  fixtures       Render photos, camera paths and host-only reference boxes
  photo-motion   Render straight and curved camera paths, with clean and annotated videos
  camera-video   Encode clean frames for the emulator's rear camera
  score          Score existing Android predictions without a device
  overview       Show the camera path beside the scored Android predictions
With no subcommand, replay on Android using the options below.
USAGE
        ;;
esac
if [[ -n ${AICAMERA_TRACKING_PYTHON:-} ]]; then
    python="$AICAMERA_TRACKING_PYTHON"
else
    deps="$root/tools/tracking_eval/requirements.txt"
    interpreter="$(command -v python3)"
    if ! "$interpreter" -c 'import sys; sys.exit(not ((3, 10) <= sys.version_info[:2] <= (3, 12)))'; then
        if command -v uv >/dev/null; then
            uv python install 3.10
            interpreter="$(uv python find 3.10)"
        else
            echo 'Tracking dependencies require Python 3.10–3.12 or uv.' >&2
            exit 2
        fi
    fi
    key="$("$interpreter" -c 'import sys; print(sys.implementation.cache_tag)')-$(sha256sum "$deps" | cut -c1-16)"
    envdir="${XDG_CACHE_HOME:-$HOME/.cache}/aicamera/tracking-eval/$key"
    mkdir -p "$(dirname "$envdir")"
    exec 9>"$envdir.lock"
    flock 9
    if [[ ! -f "$envdir/.installed" ]]; then
        if command -v uv >/dev/null; then
            uv venv --allow-existing --python "$interpreter" "$envdir"
            uv pip install --python "$envdir/bin/python" -r "$deps"
        else
            "$interpreter" -m venv "$envdir"
            "$envdir/bin/python" -m pip install -r "$deps"
        fi
        touch "$envdir/.installed"
    fi
    flock -u 9
    python="$envdir/bin/python"
fi
exec "$python" "$root/tools/tracking_eval/$entry" "$@"
