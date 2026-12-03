#!/usr/bin/env bash
# Compare app-rendered looks on the implementation pack's unchanged photography fixtures.
set -euo pipefail
if (( $# < 3 || $# > 4 )); then
    echo "Usage: $0 SERIAL INSTALLED_BUILD_DIRECTORY NEW_OUTPUT_DIRECTORY [baseline|catalog]" >&2
    exit 2
fi
root=$(cd "$(dirname "$0")/../.." && pwd)
serial=$1
build=$2
out=$3
mode=${4:-catalog}
[[ $mode == baseline || $mode == catalog ]]
pack="$root/docs/AICamera_三轮实施包/AICamera_实施包"
python=${PYTHON:-python3}
adb=("${AICAMERA_DEVICE_ADB:-$root/scripts/adb.sh}" -s "$serial")
mkdir -p "$(dirname "$out")"
mkdir "$out"
out=$(cd "$out" && pwd)
for apk in app-debug.apk app-debug-androidTest.apk; do
    pkg=com.example.ai_camera
    if [[ $apk == *androidTest.apk ]]; then pkg+=.test; fi
    path=$("${adb[@]}" shell pm path "$pkg" | tr -d '\r' | sed -n 's/^package://p' | head -1)
    hash=$("${adb[@]}" shell sha256sum "$path" | cut -d ' ' -f 1)
    [[ $hash == "$(sha256sum "$build/$apk" | cut -d ' ' -f 1)" ]] || { echo "$pkg differs from supplied build" >&2; exit 1; }
    echo "$hash  $apk" >> "$out/installed.sha256"
done
"${adb[@]}" shell getprop ro.product.model > "$out/device.txt"
stage=$(mktemp -d)
backup="files/cloud-eval-$(basename "$stage")"
saved=false
staged=false
cleanup() {
    if [[ $staged == true ]]; then "${adb[@]}" shell run-as com.example.ai_camera rm -rf files/cloud-eval; fi
    if [[ $saved == true ]]; then "${adb[@]}" shell run-as com.example.ai_camera mv "$backup" files/cloud-eval; fi
    rm -rf "$stage"
}
trap cleanup EXIT
cp -- "$pack"/test-images/*.jpg "$stage/"
"$python" "$pack/download_test_images.py" --manifest "$pack/manifest.json" --output "$stage" --verify-only > "$out/verify.txt"
"$python" - "$pack/manifest.json" "$stage" <<'PY'
import json, sys
from pathlib import Path

manifest, stage = map(Path, sys.argv[1:])
# Fixed probes for rendering and export. These labels do not represent model selections.
probes = dict(landscape_peyto="VIVID_LANDSCAPE", portrait_daylight="SOFT_PORTRAIT",
              portrait_window="WARM_LIGHT", architecture_taj="MONO", night_cityhall="SOFT_FILM",
              food_restaurant="CLEAR", animal_cat="WARM_LIGHT")
(stage / "plan").mkdir()
rows = []
for photo in json.loads(manifest.read_text())["images"]:
    key = photo["id"]
    preset = probes[key]
    rows.append(dict(id=key, sha256=photo["expected_sha256"], width=photo["width"],
                     height=photo["height"], probe=preset, subject_box=[0, 0, 1, 1]))
    # Legacy static filter replay expects a completed composition. Keep the whole input for color QA.
    plan = dict(decision="keep", crop_rect=[0, 0, 1, 1], target_zoom=1,
                filter_proposals=[dict(filter_id=preset, strength=0.65)])
    (stage / "plan" / (key + ".json")).write_text(json.dumps(plan))
(stage / "manifest.json").write_text(json.dumps(rows, indent=2) + "\n")
PY
cp "$stage/manifest.json" "$out/inputs.json"
if "${adb[@]}" shell run-as com.example.ai_camera test -d files/cloud-eval; then
    "${adb[@]}" shell run-as com.example.ai_camera mv files/cloud-eval "$backup"
    saved=true
fi
"${adb[@]}" shell run-as com.example.ai_camera mkdir -p files/cloud-eval
staged=true
. "$root/tools/cloud_eval/device-files.sh"
push_archive "$stage" .
"${adb[@]}" shell cmd power wakeup
method=testExportCatalogAndPhotos
result=catalog
extra=(-e lookCatalogReplay true)
if [[ $mode == baseline ]]; then
    method=testExportDeviceRenderedTrials
    result=trials
    extra=()
fi
AICAMERA_SERIAL="$serial" "$root/scripts/run-device-tests.sh" \
    "com.example.ai_camera.cloud.StaticFilterReplayTest#$method" "$out/instrumentation.txt" "${extra[@]}"
mkdir "$out/frames"
# Each scene carries its own full-resolution JPEG. Keep ADB archive transfers bounded per photo.
while IFS= read -r id; do
    mkdir "$out/frames/$id"
    pull_archive "files/cloud-eval/$result/$id" "$out/frames/$id" </dev/null
done < <("$python" -c 'import json, sys; print("\n".join(row["id"] for row in json.load(open(sys.argv[1]))))' "$out/inputs.json")
"$python" - "$out" "$mode" <<'PY'
import json, sys
from pathlib import Path

out = Path(sys.argv[1])
for sample in json.loads((out / "inputs.json").read_text()):
    folder = out / "frames" / sample["id"]
    if sys.argv[2] == "baseline":
        rows = json.loads((folder / "options.json").read_text())
        assert any(r["filter_id"] == sample["probe"] for r in rows)
    else:
        record = json.loads((folder / "render.json").read_text())
        assert record["source_sha256"] == sample["sha256"]
        assert (folder / "capture.jpg").is_file() and len(record["looks"]) >= 6
PY
