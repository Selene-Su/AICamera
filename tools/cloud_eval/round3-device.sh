#!/usr/bin/env bash
# Run only the static Android stages; never take a camera photo or use the user's gallery.
set -euo pipefail
serial=${1:?serial}
root=$(cd "$(dirname "$0")/../.." && pwd)
output=$(cd "${2:?output}" && pwd)
mode=${3:?A, B or C}
stage=${4:?proofs, trials or final}
app_build=${5:?directory containing the installed app APK}
test_build=${6:-$app_build}
[[ "$mode" =~ ^[ABC]$ ]]
case "$stage" in
    proofs) [[ $mode == C ]]; src=inputs; plan=draft; method=FixedJointProofReplayTest#testExportShortlists; extra=(-e fixedJointProofs true);;
    trials) src=inputs; plan=plan; method=StaticFilterReplayTest#testExportDeviceRenderedTrials; extra=();;
    final) src="$mode/crops"; method=FixedSelectedExportTest#testExportFrozenSelection; extra=(-e fixedSelectedExport true);;
    *) exit 2 ;;
esac
adb=("${AICAMERA_DEVICE_ADB:-$root/scripts/adb.sh}" -s "$serial")
. "$root/tools/cloud_eval/device-files.sh"
proofdir="$output/$mode"
log="$proofdir/$stage-instrumentation.txt"
mkdir -p "$proofdir"
for item in app test; do
    pkg=com.example.ai_camera
    apk="$app_build/app-debug.apk"
    if [[ $item == test ]]; then pkg+=.test; apk="$test_build/app-debug-androidTest.apk"; fi
    remote=$("${adb[@]}" shell pm path "$pkg" | tr -d '\r' | sed -n 's/^package://p' | head -1)
    expected=$(sha256sum "$apk" | cut -d ' ' -f1)
    [[ "$expected" == "$("${adb[@]}" shell sha256sum "$remote" | cut -d ' ' -f1)" ]]
    echo "$expected $pkg" >> "$log.apk-hashes"
done
temp=$(mktemp -d)
remote="files/cloud-eval"
backup="$remote-$(basename "$temp")"
saved=false
created=false
cleanup() {
    if $created; then "${adb[@]}" shell run-as com.example.ai_camera rm -rf "$remote"; fi
    if $saved; then "${adb[@]}" shell run-as com.example.ai_camera mv "$backup" "$remote"; fi
    rm -rf "$temp"
}
trap cleanup EXIT
if "${adb[@]}" shell run-as com.example.ai_camera test -d "$remote"; then
    "${adb[@]}" shell run-as com.example.ai_camera mv "$remote" "$backup"
    saved=true
fi
"${adb[@]}" shell run-as com.example.ai_camera mkdir -p "$remote"
created=true
if [[ $stage == final ]]; then
    push_archive "$output/$src" .
else
    cp "$output/$src/"*.jpg "$temp/"
    mkdir "$temp/plan"
    python3 - "$output/$src/manifest.json" "$output/$mode/$plan" "$temp" "$stage" <<'PY'
import json, pathlib, shutil, sys
manifest, plans, output = map(pathlib.Path, sys.argv[1:4])
allowed = {'compare'} if sys.argv[4] == 'proofs' else {'keep','refine'}
cases = []
for row in json.loads(manifest.read_text()):
    path = plans / (row['id']+'.json')
    if json.loads(path.read_text()).get('decision') in allowed:
        cases.append(row)
        shutil.copy(path, output/'plan'/path.name)
(output/'manifest.json').write_text(json.dumps(cases))
PY
    push_archive "$temp" .
fi
"${adb[@]}" shell cmd power wakeup
AICAMERA_SERIAL="$serial" "$root/scripts/run-device-tests.sh" "com.example.ai_camera.cloud.$method" "$log" "${extra[@]}"
mkdir -p "$proofdir/$stage"
pull_archive "$remote/$stage" "$proofdir/$stage"
