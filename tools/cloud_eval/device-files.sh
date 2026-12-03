# The caller sets the adb command array. A regular tar works with host Windows ADB as well.
push_archive() (
    set -e
    source_dir=$1
    shift
    archive=$(mktemp)
    remote=$("${adb[@]}" shell mktemp /data/local/tmp/cloud-eval-XXXXXXXX | tr -d '\r')
    trap 'rm -f -- "$archive"; "${adb[@]}" shell rm -f "$remote"' EXIT
    tar -C "$source_dir" -cf "$archive" "$@"
    "${adb[@]}" push "$archive" "$remote" >/dev/null
    "${adb[@]}" shell "run-as com.example.ai_camera tar -C files/cloud-eval -xf - < '$remote'"
)

# Read a file via ADB's file transfer protocol, which also supports legacy Windows clients.
# The source is a fixed app-private directory below files/cloud-eval.
pull_archive() (
    set -e
    source_dir=$1
    output_dir=$2
    archive=$(mktemp)
    remote=$("${adb[@]}" shell mktemp /data/local/tmp/cloud-eval-XXXXXXXX | tr -d '\r')
    trap 'rm -f -- "$archive"; "${adb[@]}" shell rm -f "$remote"' EXIT
    "${adb[@]}" shell "run-as com.example.ai_camera tar -C '$source_dir' -cf - . > '$remote'"
    "${adb[@]}" pull "$remote" "$archive" >/dev/null
    expected=$("${adb[@]}" shell sha256sum "$remote" | cut -d ' ' -f 1)
    [[ "$expected" == "$(sha256sum "$archive" | cut -d ' ' -f 1)" ]]
    tar -tf "$archive" >/dev/null
    tar -C "$output_dir" -xf "$archive"
)
