#!/usr/bin/env bash
# Export Camera B's actual Android recommendations and the app's native photo-review pixels.
set -euo pipefail
if (( $# < 4 )); then
    echo "Usage: $0 SERIAL BUILD_DIRECTORY NEW_OUTPUT_DIRECTORY PHOTO_ID [PHOTO_ID ...]" >&2
    exit 2
fi
root=$(cd "$(dirname "$0")/../.." && pwd)
serial=$1; build=$2; out=$3; shift 3
mkdir -p "$(dirname "$out")"
mkdir "$out"
out=$(cd "$out" && pwd)
adb=("${AICAMERA_DEVICE_ADB:-$root/scripts/adb.sh}" -s "$serial")
tempdir=$(mktemp -d)
backup="files/qa-device-looks-$(basename "$tempdir")"
saved=false
staged=false
cleanup() {
    if [[ "$staged" == true ]]; then "${adb[@]}" shell run-as com.example.ai_camera rm -rf files/cloud-eval; fi
    if [[ "$saved" == true ]]; then "${adb[@]}" shell run-as com.example.ai_camera mv "$backup" files/cloud-eval; fi
    rm -rf "$tempdir"
}
trap cleanup EXIT
for file in app-debug.apk app-debug-androidTest.apk; do
    pkg=com.example.ai_camera
    if [[ "$file" == app-debug-androidTest.apk ]]; then pkg+=.test; fi
    local_hash=$(sha256sum "$build/$file" | cut -d ' ' -f 1)
    installed=$("${adb[@]}" shell pm path "$pkg" | tr -d '\r' | sed -n 's/^package://p')
    [[ -n "$installed" ]]
    device_hash=$("${adb[@]}" shell sha256sum "$installed" | cut -d ' ' -f 1)
    [[ "$local_hash" == "$device_hash" ]] || { echo "$pkg does not match $build/$file" >&2; exit 1; }
    printf '%s  %s\n' "$device_hash" "$file" >> "$out/installed.sha256"
done
python3 - "$root/tools/cloud_eval/samples" "$tempdir" "$@" <<'PY'
import hashlib, json, pathlib, shutil, sys
source, dest = map(pathlib.Path, sys.argv[1:3])
samples = {row["id"]: row for row in json.loads((source / "manifest.json").read_text())}
ids = sys.argv[3:]
assert len(ids) == len(set(ids))
selected = [samples[key] for key in ids]
for row in selected:
    photo = source / (row["id"] + ".jpg")
    assert hashlib.sha256(photo.read_bytes()).hexdigest() == row["sha256"], photo
    shutil.copyfile(photo, dest / photo.name)
(dest / "manifest.json").write_text(json.dumps(selected, indent=2, ensure_ascii=False) + "\n")
PY
cp "$tempdir/manifest.json" "$out/inputs.json"
if "${adb[@]}" shell run-as com.example.ai_camera test -d files/cloud-eval; then
    "${adb[@]}" shell run-as com.example.ai_camera mv files/cloud-eval "$backup"
    saved=true
fi
"${adb[@]}" shell run-as com.example.ai_camera mkdir files/cloud-eval
staged=true
. "$root/tools/cloud_eval/device-files.sh"
push_archive "$tempdir" .
"${adb[@]}" shell cmd power wakeup
run_class() {
    AICAMERA_SERIAL="$serial" "$root/scripts/run-device-tests.sh" \
        "com.example.ai_camera.camerab.$1" "$out/$2-instrumentation.txt" "${@:3}"
}
run_class 'CloudBaselineReplayTest#testFixedPhotos' analysis
"${adb[@]}" exec-out run-as com.example.ai_camera cat files/cloud-eval/legacy.jsonl > "$out/analysis.jsonl"
run_class 'StaticDeviceLookReplayTest#testRenderRankedLooks' render -e renderRankedLooks true
mkdir "$out/frames"
pull_archive files/cloud-eval/device-looks "$out/frames"
python3 - "$out" <<'PY'
import json, pathlib, sys
out = pathlib.Path(sys.argv[1])
samples = json.loads((out / "inputs.json").read_text())
rankings = {row["id"]: row for row in map(json.loads, (out / "analysis.jsonl").read_text().splitlines())}
assert set(rankings) == {row["id"] for row in samples}
summary = []
for sample in samples:
    key = sample["id"]
    folder = out / "frames" / key
    report = json.loads((folder / "render.json").read_text())
    assert report["sourceSha256"] == sample["sha256"]
    assert report["target_zoom"] == rankings[key]["target_zoom"]
    group = next(g for g in report["groups"] if g["zoomRatio"] == report["target_zoom"])
    chosen = next(r for r in group["looks"] if r["lookId"] == group["recommendedLookId"])
    assert report["selectedFile"] == chosen["file"]
    for g in report["groups"]:
        for r in g["looks"]:
            assert 1 <= r["lookScore"] <= 10, "No measured NIMA score: " + key
            path = folder / r["file"]
            assert path.is_file() and path.stat().st_size > 0, path
    summary.append({"id": key, "sourceSha256": sample["sha256"], "selectedGroup": group["id"],
                    "crop_rect": group["crop_rect"], "target_zoom": group["zoomRatio"],
                    "filter_id": chosen["lookId"], "strength": chosen["appliedStrength"],
                    "sdk_config": chosen["config"], "nima_score": chosen["lookScore"],
                    "elapsed_ms": rankings[key]["elapsed_ms"],
                    "image": (folder / chosen["file"]).relative_to(out).as_posix(),
                    "candidates": (folder / "render.json").relative_to(out).as_posix()})
(out / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n")
PY
