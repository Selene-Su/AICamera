#!/usr/bin/env bash
# Reuse the existing, running Docker Desktop build container from WSL.
set -euo pipefail

usage() {
    cat <<'USAGE'
Usage: ./scripts/fixed-docker-build.sh [--assemble-only] [--benchmark] [--archive]
       ./scripts/fixed-docker-build.sh --retention-report
       AICAMERA_HISTORY_THROUGH=<run-id> ./scripts/fixed-docker-build.sh --history-report|--prune-history

Build in the existing running aicamera-build container. By default run the
debug build, JVM unit tests, Android Lint and the instrumented test APK (compile only). --assemble-only skips the tests
and Lint; --benchmark additionally builds and validates a benchmark APK.
Artifacts: artifacts/fixed-docker/<Shanghai timestamp>-<pid>/
Keep the newest 2 ordinary APK sets and 1 compiled container workspace. --archive pins both for this run.
AICAMERA_KEEP_BUILDS (at least 1) and AICAMERA_KEEP_WORKSPACES (0 or more) override those counts.
Older managed runs retain checksums, logs, reports and source snapshots. AICAMERA_PROTECT_RUNS accepts
space-separated run IDs. --retention-report lists automatic pruning candidates and allocated bytes.
--history-report audits unmarked container builds up to the supplied run ID. --prune-history applies
that same limited cleanup. Both keep source, evidence, shared SDK, signing and dependency caches.
Set AICAMERA_DOCKER to the path to Docker Desktop's docker.exe if needed.
Set AICAMERA_CLOUD_URL to the HTTPS address of the camera backend to override USB loopback.
No container, image, or volume is created, started, stopped, or removed.
USAGE
}

checks=1
benchmark=0
pin=ordinary
operation=build
for arg in "$@"; do
    case "$arg" in
        --assemble-only) checks=0 ;;
        --benchmark) benchmark=1 ;;
        --archive) pin=archive ;;
        --retention-report) operation=report ;;
        --history-report) operation=history-report ;;
        --prune-history) operation=history-prune ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
done

root="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd -P)"
exports="$root/artifacts/fixed-docker"
retention="$root/scripts/retain-fixed-builds.sh"
[[ $(realpath -m -- "$exports") == "$exports" ]] || { echo 'Build export root resolves outside its project path.' >&2; exit 2; }
keep_exports=${AICAMERA_KEEP_BUILDS:-2}
keep_work=${AICAMERA_KEEP_WORKSPACES:-1}
[[ $keep_exports =~ ^[1-9][0-9]{0,3}$ && $keep_work =~ ^(0|[1-9][0-9]{0,3})$ ]] || {
    echo 'Invalid build retention count; see --help.' >&2; exit 2;
}
if [[ $operation == report && -d $exports ]]; then
    (cd "$exports" && AICAMERA_RETENTION_ROOT="$exports" bash "$retention" exports report "$keep_exports")
    du -s -B1 -- "$exports"
fi
docker_cli="${AICAMERA_DOCKER:-$(command -v docker.exe || command -v docker || true)}"
if [[ -z "$docker_cli" || ! -x "$docker_cli" ]]; then
    echo 'Docker Desktop docker.exe not found; set AICAMERA_DOCKER to its path.' >&2
    exit 2
fi
docker_command() { bash "$root/scripts/host-exec.sh" "$docker_cli" "$@"; }
container=aicamera-build
if [[ "$(docker_command inspect --format '{{.State.Running}}' "$container" | tr -d '\r')" != true ]]; then
    echo "Existing container $container must already be running." >&2
    exit 2
fi
workspace_retention() {
    docker_command exec -i -w /work/runs --env AICAMERA_RETENTION_ROOT=/work/runs \
        --env "AICAMERA_PROTECT_RUNS=${AICAMERA_PROTECT_RUNS:-}" \
        --env "AICAMERA_HISTORY_THROUGH=${AICAMERA_HISTORY_THROUGH:-}" \
        "$container" bash -s -- workspaces "$1" "$keep_work" "${2:-}" "$pin" < "$retention"
}
if [[ $operation != build ]]; then workspace_retention "$operation"; exit; fi

run_id="$(TZ=Asia/Shanghai date +%Y%m%d-%H%M%S)-$$"
run_dir="/work/runs/$run_id"
output="$exports/$run_id"
mkdir -p -- "$exports"
mkdir -- "$output"
image_id="$(docker_command inspect --format '{{.Image}}' "$container" | tr -d '\r')"
docker_command inspect --format '{{json .State}}' "$container" > "$output/container-state.json"
printf '%s\n' "$image_id" > "$output/image-id.txt"
printf 'Container: %s\nRun: %s\nArtifacts: %s\n' "$container" "$run_id" "$output"

# A unique run owns its own input and export. All source bytes cross stdin,
# avoiding a Docker Desktop bind mount of the WSL workspace.
docker_command exec "$container" mkdir -p /work/runs
docker_command exec "$container" mkdir "$run_dir"
docker_command exec "$container" touch "$run_dir/.fixed-build-in-progress"
docker_command exec "$container" mkdir "$run_dir/input"
tar -C "$root" -cf - \
    build.gradle.kts settings.gradle.kts gradle.properties gradlew gradlew.bat \
    gradle app/build.gradle.kts app/src docker/build-android.sh docker/Download.java \
    camera-b-sdk/dist camera-b-sdk/assets camera-b-sdk/licenses camera-b-sdk/public/licenses camera-b-sdk/ASSETS.json |
    docker_command exec -i "$container" tar -C "$run_dir/input" -xf -

backend_env=()
if [[ -n "${AICAMERA_CLOUD_URL:-}" ]]; then
    backend_env+=(--env "ORG_GRADLE_PROJECT_cloudCameraUrl=$AICAMERA_CLOUD_URL")
fi
set +e
docker_command exec "${backend_env[@]}" \
    --env "AICAMERA_RUN_ID=$run_id" \
    --env "AICAMERA_SOURCE_DIR=$run_dir/input" \
    --env "AICAMERA_RUN_CHECKS=$checks" \
    --env "AICAMERA_RUN_BENCHMARK=$benchmark" \
    --env "AICAMERA_IMAGE=$image_id" \
    "$container" bash "$run_dir/input/docker/build-android.sh" 2>&1 | tee "$output/container-console.log"
build_pipeline=("${PIPESTATUS[@]}")
build_status=${build_pipeline[0]}
set -e
printf '%s\n' "$build_status" > "$output/container-exit-code.txt"

# Recover logs and partial reports even if the build failed.
set +e
docker_command exec "$container" tar -C "$run_dir/export" -cf - . | tar -C "$output" -xf -
export_pipeline=("${PIPESTATUS[@]}")
export_status=${export_pipeline[0]}
extract_status=${export_pipeline[1]}
set -e
if (( build_status != 0 )); then
    if (( build_pipeline[1] == 0 && export_status == 0 && extract_status == 0 )); then
        workspace_retention finish "$run_id"
    fi
    echo "Build failed (exit $build_status); inspect $output." >&2
    exit "$build_status"
fi
if (( build_pipeline[1] != 0 || export_status != 0 || extract_status != 0 )); then
    echo "Could not export all build artifacts; inspect $output." >&2
    exit 1
fi
variants=(debug)
if (( benchmark )); then variants+=(benchmark); fi
for variant in "${variants[@]}"; do
    (cd "$output" && sha256sum --check --strict "app-$variant.apk.sha256")
done
if (( checks )); then
    (cd "$output" && sha256sum --check --strict app-debug-androidTest.apk.sha256)
    [[ -f "$output/checks/gradle-exit-code.txt" && "$(tr -d '\r\n' < "$output/checks/gradle-exit-code.txt")" == 0 ]] &&
        [[ -n "$(find "$output/checks/test-results" -type f -name 'TEST-*.xml' -print -quit)" ]] &&
        [[ -n "$(find "$output/checks/reports" -type f -name 'lint-results-debug.*' -print -quit)" ]] || {
            echo "Expected passing test and Lint reports were not exported. Inspect $output." >&2
            exit 1
        }
fi
(cd "$exports" && AICAMERA_RETENTION_ROOT="$exports" bash "$retention" exports finish "$keep_exports" "$run_id" "$pin")
workspace_retention finish "$run_id"
printf 'Validated artifacts: %s\n' "$output"
