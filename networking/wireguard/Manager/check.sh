#!/usr/bin/env bash
# Build only the test APK. No emulator, network, Android source tree or privileged operations.
set -euo pipefail
umask 077
if (($# != 1)); then
    echo "Usage: $0 PRIVATE_OUTPUT_DIRECTORY" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
root=$(cd "$here/../../.." && pwd -P)
out=$(realpath -m "$1")
case "$out/" in
    "$root/"*)
        echo "Choose a private directory outside the checkout" >&2
        exit 2
        ;;
esac
mkdir -p "$out"
if [[ ! -O "$out" ]] || (((8#$(stat -c %a "$out") & 077) != 0)); then
    echo "Use a private output directory owned by this user" >&2
    exit 2
fi
sdk=${ANDROID_HOME:?Set ANDROID_HOME to an SDK with Android 35 and build-tools 35.0.0}
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"
stage=$(mktemp -d "$out/stage.XXXXXXXX")
app="$stage/Manager"
lib="$app/src/org/jesusos/wireguard"
mkdir -p "$app" "$stage/host" "$stage/api" "$stage/gen"
cp -R "$here"/{AndroidManifest.xml,res,src} "$app/"
cp "$here"/../{policy,profiles,store}/src/org/jesusos/wireguard/*.java "$lib/"

# The host test swaps the Android store for a memory vault. Test inputs stay off the APK.
host=()
for file in "$lib"/*.java; do
    if [[ ${file##*/} != ProfileStore.java ]]; then host+=("$file"); fi
done
javac --release 11 -Xlint:all -Werror -encoding UTF-8 -d "$stage/host" "${host[@]}" \
    "$here/../profiles/tests/org/jesusos/wireguard/"{Fixtures,FakeBackend}.java \
    "$here/tests/org/jesusos/wireguard/ManagerSessionTest.java"
java -cp "$stage/host" org.jesusos.wireguard.ManagerSessionTest

# Compile against the SDK alone so that a host JDK method cannot mask a missing Android API.
"$tools/aapt2" compile --dir "$app/res" -o "$stage/resources.zip"
"$tools/aapt2" link -I "$platform" --manifest "$app/AndroidManifest.xml" \
    --java "$stage/gen" -o "$stage/base.apk" "$stage/resources.zip"
javac -source 8 -target 8 -Xlint:all,-options -Werror -encoding UTF-8 -proc:none \
    -bootclasspath "$platform:$tools/core-lambda-stubs.jar" -d "$stage/api" \
    "$lib"/*.java "$app"/src/org/jesusos/wgmanager/*.java "$stage/gen/org/jesusos/wgmanager/R.java"

"$root/apps/Assistant/build.sh" "$out" "$app"
apk="$out/Manager.apk"
"$tools/zipalign" -c 4 "$apk"
"$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml >"$stage/manifest.txt"
if grep -Eq 'E: (uses-permission|permission|provider|receiver|service|activity-alias|instrumentation)' "$stage/manifest.txt"; then
    echo "Unexpected permission or component" >&2
    exit 1
fi
[[ $(grep -c 'E: activity ' "$stage/manifest.txt") == 1 ]]
grep -Eq ':testOnly\([^)]+\)=true' "$stage/manifest.txt"
grep -Eq ':allowBackup\([^)]+\)=false' "$stage/manifest.txt"
grep -Eq ':excludeFromRecents\([^)]+\)=true' "$stage/manifest.txt"
"$tools/aapt2" dump badging "$apk" >"$stage/badging.txt"
grep -Fq "launchable-activity: name='org.jesusos.wgmanager.ManagerActivity'" "$stage/badging.txt"
echo "Test-only offline Manager APK checks passed"
