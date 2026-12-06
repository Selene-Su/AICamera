#!/usr/bin/env bash
# Build the v0.1 camera in Linux volumes.
# The source directory and optional host license/key inputs are read-only.
set -euo pipefail

run_id="${AICAMERA_RUN_ID:?AICAMERA_RUN_ID is required}"
case "$run_id" in *[!A-Za-z0-9_-]*|'') echo 'Invalid build run id' >&2; exit 2;; esac
source_dir="${AICAMERA_SOURCE_DIR:-/source}"
case "$source_dir" in /*) ;; *) echo 'AICAMERA_SOURCE_DIR must be absolute' >&2; exit 2;; esac
export ANDROID_HOME=/opt/android-sdk
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export GRADLE_USER_HOME=/root/.gradle
export ANDROID_USER_HOME=/root/.android
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/cmdline-tools/22.0/bin:$PATH"

# All shared caches and the persistent debug signing key are serialized.
command -v flock >/dev/null || { echo 'Official JDK image is missing flock' >&2; exit 2; }
exec 9>/work/aicamera-build.lock
flock -n 9 || { echo 'Another AICamera Linux build owns the shared cache lock. Retry after it finishes.' >&2; exit 3; }
project="/work/runs/$run_id/project"
output="/work/runs/$run_id/export"
mkdir -p "$project" "$output" "$ANDROID_USER_HOME"
exec > >(tee "$output/build.log") 2>&1
echo "AICAMERA_DOCKER_BUILD run=$run_id scope=v0.1"
java -version

# Only source/config files are imported. Windows SDK/cache/build outputs and
# machine-local properties never enter the Linux build directory.
for path in build.gradle.kts settings.gradle.kts gradle.properties gradlew gradlew.bat app/build.gradle.kts app/personal-cloud.gradle; do
    test -f "$source_dir/$path" || { echo "Missing source file: $path"; exit 4; }
    mkdir -p "$project/$(dirname "$path")"
    cp "$source_dir/$path" "$project/$path"
done
test -d "$source_dir/gradle" && test -d "$source_dir/app/src"
if find "$source_dir/gradle" "$source_dir/app/src" -type l -print -quit | grep -q .; then
    echo 'Source tree contains symlinks; source import stopped.'; exit 4
fi
cp -a "$source_dir/gradle" "$project/gradle"
cp -a "$source_dir/app/src" "$project/app/src"
if [[ ${ORG_GRADLE_PROJECT_personalCloud:-false} == true ]]; then
    mkdir -p "$project/server"
    cp "$source_dir"/server/*.py "$project/server/"
fi
camera_b_sdk=modules/camera-b-sdk
mkdir -p "$project/$camera_b_sdk/public"
cp -a "$source_dir/$camera_b_sdk"/{dist,assets,licenses,ASSETS.json} "$project/$camera_b_sdk/"
cp -a "$source_dir/$camera_b_sdk/public/licenses" "$project/$camera_b_sdk/public/"
cd "$project"
find . -type f -print0 | sort -z | xargs -0 sha256sum > "$output/source-sha256.txt"
if grep -a -r -l -- '%TSD-Header' .; then
    echo 'Encrypted file header found in imported project sources. Source import stopped.'; exit 4
fi
chmod +x gradlew
printf 'sdk.dir=/opt/android-sdk\n' > local.properties
printf '%s  %s\n' 'ad2b2332f130c12470191835865d49b1a0d474570a964eef798bf7387e4ae510' 'app/src/main/assets/models/yolo26s_w8a32.tflite' | sha256sum --check --strict

if test -d /licenses; then
    mkdir -p "$ANDROID_HOME/licenses"
    # Reuse already accepted SDK license hashes. Never auto-accept new terms.
    find /licenses -maxdepth 1 -type f -exec cp '{}' "$ANDROID_HOME/licenses/" ';'
fi
if ! test -s "$ANDROID_HOME/licenses/android-sdk-license"; then
    echo 'Existing accepted Android SDK licenses were not found. Supply -LicenseDirectory for the installed Windows SDK licenses.'
    exit 5
fi
if test -f /host-debug.keystore; then
    keytool -list -keystore /host-debug.keystore -storepass android >/dev/null || {
        echo 'Explicit host debug key is unreadable or invalid in Linux. No signing key was imported or replaced.'; exit 5;
    }
    if test -f "$ANDROID_USER_HOME/debug.keystore"; then
        if ! cmp -s /host-debug.keystore "$ANDROID_USER_HOME/debug.keystore"; then
            echo 'Host and persistent Linux debug signing keys differ. Neither key was overwritten. Choose the intended signing key before retrying.'
            exit 5
        fi
    else
        cp /host-debug.keystore "$ANDROID_USER_HOME/debug.keystore"
        chmod 600 "$ANDROID_USER_HOME/debug.keystore"
    fi
fi

tools_url='https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip'
tools_sha256='4e4c464f145a7512b57d088ac6c278c03c9eea610886b35a5e0804e74eedf583'
tools_sha1='040d3996a65543d22ec4bf73e4c37aa37a8d4af4'
tools_zip="$ANDROID_HOME/commandlinetools-linux-15859902_latest.zip"
if ! test -x "$ANDROID_HOME/cmdline-tools/22.0/bin/sdkmanager"; then
    if ! test -f "$tools_zip"; then
        java "$source_dir/docker/Download.java" "$tools_url" "$tools_zip.part"
        mv "$tools_zip.part" "$tools_zip"
    fi
    printf '%s  %s\n' "$tools_sha256" "$tools_zip" | sha256sum --check --strict
    printf '%s  %s\n' "$tools_sha1" "$tools_zip" | sha1sum --check --strict
    staging="$ANDROID_HOME/cmdline-tools/install-$run_id"
    mkdir -p "$staging"
    (cd "$staging" && jar --extract --file "$tools_zip")
    chmod +x "$staging/cmdline-tools/bin/"*
    mv "$staging/cmdline-tools" "$ANDROID_HOME/cmdline-tools/22.0"
fi

cat > "$output/toolchain.txt" <<EOF
image=${AICAMERA_IMAGE:-unknown}
commandLineToolsPackage=cmdline-tools;22.0
commandLineToolsUrl=$tools_url
commandLineToolsSha256=$tools_sha256
commandLineToolsSha1=$tools_sha1
checksumSource=https://developer.android.com/studio
metadataSource=https://dl.google.com/android/repository/repository2-3.xml
platformPackage=platforms;android-37.0
buildToolsPackage=build-tools;36.0.0
gradleUserHome=$GRADLE_USER_HOME
androidUserHome=$ANDROID_USER_HOME
EOF

# No host ADB or USB access is used. Gradle may provision Linux platform-tools
# as an SDK dependency; this does not run an ADB server or change Windows ADB.
sdkmanager --sdk_root="$ANDROID_HOME" --install 'platforms;android-37.0' 'build-tools;36.0.0' </dev/null
test -f "$ANDROID_HOME/platforms/android-37.0/android.jar"
test -x "$ANDROID_HOME/build-tools/36.0.0/aapt2"
cat "$ANDROID_HOME/platforms/android-37.0/source.properties" >> "$output/toolchain.txt"
cat "$ANDROID_HOME/build-tools/36.0.0/source.properties" >> "$output/toolchain.txt"

# Run under Linux with Linux-owned caches. Disable configuration-cache reuse
# so a snapshot cannot refer to another run's absolute project directory.
gradle_tasks=(':app:assembleDebug')
if test "${AICAMERA_RUN_BENCHMARK:-0}" = '1'; then
    gradle_tasks+=(':app:assembleBenchmark')
fi
if test "${AICAMERA_RUN_CHECKS:-0}" = '1'; then
    gradle_tasks+=(':app:testDebugUnitTest' ':app:lintDebug' ':app:assembleDebugAndroidTest')
fi
set +e
./gradlew "${gradle_tasks[@]}" --no-daemon --no-configuration-cache --console=plain
gradle_exit=$?
set -e
if test "${AICAMERA_RUN_CHECKS:-0}" = '1'; then
    mkdir -p "$output/checks/reports"
    if test -d app/build/reports; then cp -a app/build/reports/. "$output/checks/reports/"; fi
    if test -d app/build/test-results; then cp -a app/build/test-results "$output/checks/test-results"; fi
    printf '%s\n' "$gradle_exit" > "$output/checks/gradle-exit-code.txt"
fi
if test "$gradle_exit" -ne 0; then
    echo "Gradle or requested checks failed (exit $gradle_exit). No APK was exported."
    exit "$gradle_exit"
fi
if test "${AICAMERA_RUN_CHECKS:-0}" = '1'; then
    cp app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk "$output/app-debug-androidTest.apk"
    (cd "$output" && sha256sum app-debug-androidTest.apk > app-debug-androidTest.apk.sha256)
fi
# Compare decompressed APK resources with the handed-off SDK for both APK variants.
for required in dist/index.js assets/photo-models/{gaic.onnx,nima.onnx,ort-wasm-simd-threaded.wasm} assets/luts/t3-kodak-portra-400.rgb; do
    test -s "$camera_b_sdk/$required" || { echo "Missing camera B SDK input: $required"; exit 6; }
done
(cd "$camera_b_sdk" && { find dist -name '*.js' -type f -print0; find assets licenses public/licenses -type f -print0; printf 'ASSETS.json\0'; } |
    sort -z | xargs -0 sha256sum) > "$output/camera-b-runtime.sha256"
variants=(debug)
if test "${AICAMERA_RUN_BENCHMARK:-0}" = '1'; then variants+=(benchmark); fi
for variant in "${variants[@]}"; do
    apk="app/build/outputs/apk/$variant/app-$variant.apk"
    test -s "$apk"
    if test "$(od -An -tx1 -N4 "$apk" | tr -d ' \n')" != '504b0304'; then
        echo "APK ZIP header is invalid: $variant"; exit 6
    fi
    # Keep the original debug report names for existing scripts.
    suffix=""
    if test "$variant" != debug; then suffix="-$variant"; fi
    jar --list --file "$apk" > "$output/apk-entries$suffix.txt"
    grep -qx 'AndroidManifest.xml' "$output/apk-entries$suffix.txt"
    grep -q '^classes.*\.dex$' "$output/apk-entries$suffix.txt"
    camera_b_check=$(mktemp -d "$project/app/build/.camera-b-check-XXXXXX")
    (cd "$camera_b_check" && jar --extract --file "$project/$apk" assets/camera-b &&
        cd assets/camera-b && sha256sum --check --strict --quiet "$output/camera-b-runtime.sha256")
    rm -r "$camera_b_check"
    "$ANDROID_HOME/build-tools/36.0.0/apksigner" verify --verbose --print-certs "$apk" > "$output/apk-signature$suffix.txt"
    "$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 -v 4 "$apk" > "$output/apk-alignment$suffix.txt"
    "$ANDROID_HOME/build-tools/36.0.0/aapt2" dump permissions "$apk" > "$output/apk-permissions$suffix.txt"
    if ! grep -q 'android.permission.INTERNET' "$output/apk-permissions$suffix.txt"; then
        echo "Missing Internet permission for cloud guidance in $variant APK."; exit 7
    fi
    cp "$apk" "$output/app-$variant.apk"
    (cd "$output" && sha256sum "app-$variant.apk" > "app-$variant.apk.sha256")
done
if test -f "$ANDROID_USER_HOME/debug.keystore"; then
    sha256sum "$ANDROID_USER_HOME/debug.keystore" > "$output/debug-keystore-sha256.txt"
fi
echo "AICAMERA_DOCKER_APK_READY $output/app-debug.apk"
