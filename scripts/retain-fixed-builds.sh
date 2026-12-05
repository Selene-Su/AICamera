#!/usr/bin/env bash
# Internal helper. fixed-docker-build.sh selects the export root or the fixed container volume.
set -eu -o pipefail
scope=${1:?}; action=${2:?}; keep=${3:?}; run=${4:-}; pin=${5:-ordinary}
base=$(pwd -P)
[[ ${AICAMERA_RETENTION_ROOT:-$base} == "$base" ]] || { echo 'Unexpected retention root.' >&2; exit 2; }
valid_id() { [[ $1 =~ ^[0-9]{8}-[0-9]{6}-[0-9]+$ ]]; }
[[ $keep =~ ^(0|[1-9][0-9]{0,3})$ ]] || { echo "Invalid retention count: $keep" >&2; exit 2; }
if [[ $action == history-* ]]; then
    valid_id "${AICAMERA_HISTORY_THROUGH:-}" || { echo 'Set AICAMERA_HISTORY_THROUGH to the last audited run ID.' >&2; exit 2; }
fi
read -r -a protected <<< "${AICAMERA_PROTECT_RUNS:-}"
for id in "${protected[@]}"; do valid_id "$id" || { echo "Invalid protected run: $id" >&2; exit 2; }; done
case "$scope/$action" in
    exports/finish|exports/report|exports/prune)
        [[ ${base##*/} == fixed-docker && $keep != 0 ]] || exit 2
        exec 9<. ;;
    workspaces/finish|workspaces/report|workspaces/prune|workspaces/history-report|workspaces/history-prune)
        [[ ${base##*/} == runs && -f ../aicamera-build.lock && ! -L ../aicamera-build.lock ]] || exit 2
        exec 9<../aicamera-build.lock ;;
    *) exit 2 ;;
esac
# The container builder holds this same lock while compiling. Host export rotation uses its own root lock.
flock -x 9
if [[ $action == history-prune ]]; then
    before=$(du -s -B1 -- . | cut -f1)
fi
if [[ $action == finish ]]; then
    valid_id "$run" && [[ -d $run && ! -L $run && ! -e $run/.fixed-build-complete &&
        ! -L $run/.fixed-build-complete ]] || exit 2
    case "$scope/$pin" in
        exports/failed|exports/rotating|exports/archive|exports/ordinary|workspaces/exported|workspaces/ordinary|workspaces/archive) ;;
        *) exit 2 ;;
    esac
    marker=$(mktemp -- "$run/.fixed-build-marker.XXXXXX")
    printf '%s\n' "$pin" > "$marker"
    mv -T -- "$marker" "$run/.fixed-build-complete"
    if [[ $scope == workspaces ]]; then rm -f -- "$run/.fixed-build-in-progress"; fi
fi

# A run can be shielded during manual archival or explicit historical cleanup.
protected_run() {
    local id
    for id in "${protected[@]}"; do [[ $1 != "$id" ]] || return 0; done
    return 1
}
owned_workspace() {
    local line
    [[ -f $1/export/build.log && $(realpath -e -- "$1/export/build.log") == "$base/$1/export/build.log" ]] || return 1
    IFS= read -r line < "$1/export/build.log" || return 1
    [[ $line == "AICAMERA_DOCKER_BUILD run=$1" || $line == "AICAMERA_DOCKER_BUILD run=$1 scope="* ]]
}
busy_workspace() {
    local path current
    for path in /proc/[0-9]*/cwd; do
        current=$(readlink "$path" 2>/dev/null) || continue
        [[ "$current" != "$base/$1" && "$current" != "$base/$1/"* ]] || return 0
    done
    # A nested mount may belong to another build or to a host. Leave that workspace intact.
    awk -v path="$base/$1" '$5 == path || index($5,path "/") == 1 {found=1} END {exit !found}' /proc/self/mountinfo
}
apks=(app-debug.apk app-benchmark.apk app-debug-androidTest.apk)
if [[ $scope == exports && $action == finish && $pin != failed ]]; then
    [[ ! -e latest || -L latest ]] || { echo 'Expected latest to be a build link.' >&2; exit 2; }
    ln -sfnT -- "$run" latest
    # Both destinations are immutable validated exports. Use same-filesystem hard links only for equal bytes.
    for apk in "${apks[@]}"; do
        file="$run/$apk"
        [[ -f $file && ! -L $file && -f $file.sha256 ]] || continue
        for other in */.fixed-build-complete; do
            previous="${other%/*}/$apk"
            [[ $previous != "$file" && ! -L ${other%/*} && ! -L $other && -f $other &&
                -f $previous && ! -L $previous && -f $previous.sha256 && ! $previous -ef $file ]] || continue
            if cmp -s "$file.sha256" "$previous.sha256" && cmp -s "$file" "$previous"; then
                if ln -- "$previous" "$run/.apk-link-$$"; then
                    chmod a-w -- "$run/.apk-link-$$"
                    mv -T -- "$run/.apk-link-$$" "$file"
                fi
                break
            fi
        done
    done
fi

remove_payload() {
    local path=$1
    [[ -e $path && ! -L $path && $(realpath -e -- "$path") == "$base/$path" ]] || return 0
    if [[ $action == report || $action == history-report ]]; then
        du -s -B1 -- "$path"
    else
        printf 'Retire %s %s\n' "$scope" "$path"
        rm -rf --one-file-system -- "$path"
    fi
}
valid_apk() {
    local id=$1 apk=$2 fingerprint name
    [[ -f $id/$apk && ! -L $id/$apk && -f $id/$apk.sha256 && ! -L $id/$apk.sha256 ]] || return 1
    read -r fingerprint name < "$id/$apk.sha256" &&
        [[ $name == "$apk" && $fingerprint =~ ^[a-f0-9]{64}$ ]] &&
        [[ $(sha256sum -- "$id/$apk" | cut -d' ' -f1) == "$fingerprint" ]]
}
shopt -s nullglob
# These names sort chronologically; give the invocation being returned to its caller first place.
mapfile -t ids < <(printf '%s\n' */ | sed 's|/$||' | LC_ALL=C sort -r)
if [[ $action == finish ]]; then ids=("$run" "${ids[@]}"); fi
kept=0; kept_failure=0; seen_current=0
for id in "${ids[@]}"; do
    valid_id "$id" && [[ -d $id && ! -L $id ]] || continue
    if [[ $id == "$run" ]]; then
        (( !seen_current )) || continue
        seen_current=1
    fi
    kind=legacy
    marker="$id/.fixed-build-complete"
    if [[ -f $marker && ! -L $marker ]]; then
        kind=$(cat -- "$marker")
        case "$scope/$kind" in
            exports/failed|exports/rotating|exports/ordinary|workspaces/exported|workspaces/ordinary) ;;
            *) continue ;;
        esac
        [[ $action != history-* ]] || continue
    elif [[ $action != history-* || -L $marker ]]; then
        continue
    fi
    if [[ $action == history-* ]]; then
        [[ $id > $AICAMERA_HISTORY_THROUGH || -e $id/.fixed-build-in-progress || -L $id/.fixed-build-in-progress ]] && continue
    fi
    protected_run "$id" && continue
    if [[ $kind == failed ]]; then
        if (( kept_failure )); then remove_payload "$id"; else kept_failure=1; fi
        continue
    fi
    if [[ $scope == workspaces ]]; then
        owned_workspace "$id" || continue
        busy_workspace "$id" && continue
    elif [[ ! -f $id/app-debug.apk || -L $id/app-debug.apk ]]; then
        continue
    fi
    if (( kept < keep )); then kept=$((kept+1)); continue; fi
    if [[ $kind == exported ]]; then
        remove_payload "$id"
        continue
    fi
    if [[ $kind == rotating ]]; then
        # Only retire a complete set whose binaries still match their build manifests.
        intact=1
        for apk in "${apks[@]}"; do
            [[ -e $id/$apk || -e $id/$apk.sha256 || -L $id/$apk || -L $id/$apk.sha256 ]] || continue
            if ! valid_apk "$id" "$apk"; then intact=0; break; fi
        done
        if (( intact )); then remove_payload "$id"; else printf 'Preserved changed build: %s\n' "$id" >&2; fi
        continue
    fi
    if [[ $scope == exports ]]; then
        for apk in "${apks[@]}"; do
            [[ -f $id/$apk && ! -L $id/$apk && -f $id/$apk.sha256 && ! -L $id/$apk.sha256 ]] || continue
            if valid_apk "$id" "$apk"; then
                remove_payload "$id/$apk"
            else
                printf 'Preserved changed APK: %s/%s\n' "$id" "$apk" >&2
            fi
        done
    else
        build="$id/project/app/build"
        for relative in intermediates generated kotlin tmp; do remove_payload "$build/$relative"; done
        # Keep output metadata, all logs/reports, and the input and project source snapshots.
        for relative in debug/app-debug.apk benchmark/app-benchmark.apk androidTest/debug/app-debug-androidTest.apk; do
            remove_payload "$build/outputs/apk/$relative"
        done
        for apk in "${apks[@]}"; do remove_payload "$id/export/$apk"; done
    fi
done
if [[ $action == history-prune ]]; then
    after=$(du -s -B1 -- . | cut -f1)
    printf 'Workspace bytes before=%s after=%s reclaimed=%s\n' "$before" "$after" "$((before - after))"
fi
