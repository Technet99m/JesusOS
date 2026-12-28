#!/usr/bin/env bash
# Test the handoff on the JVM, then package the same sources with the Jelly runner.
set -euo pipefail
umask 077
if (($# != 1)); then
    echo "Usage: $0 PRIVATE_OUTPUT_DIRECTORY" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
root=$(cd "$here/../.." && pwd -P)
out=$(realpath -m -- "$1")
case "$out/" in
    "$root/"*)
        echo "Choose a private output directory outside the checkout" >&2
        exit 2
        ;;
esac
tools="${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with platform 35 and build-tools 35.0.0}/build-tools/35.0.0"

mkdir -p "$out"
stage=$(mktemp -d "$out/stage.XXXXXXXX")
# The packaging script names the APK after this directory.
app="$stage/JellySelectionTests"
linked=org/jesusos/assistant/fixture/linked
mkdir "$app" "$stage/classes" "$stage/api"
cp -R "$here/AndroidManifest.xml" "$here/src" "$app/"
for source in "$root/apps/Assistant/src/$linked"/*.java; do
    [[ ${source##*/} == PreferencesRequestStore.java ]] && continue
    cp "$source" "$app/src/$linked/"
done

javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$stage/classes" \
    "$app/src/$linked"/*.java "$here/tests/JellyHandoffTest.java"
java -cp "$stage/classes" org.jesusos.assistant.fixture.linked.JellyHandoffTest

# Check java.* references against the Android stubs as well as the host JDK.
find "$app/src" -name '*.java' -print0 |
    xargs -0 javac -source 8 -target 8 -encoding UTF-8 -Xlint:-options -proc:none \
        -bootclasspath "$ANDROID_HOME/platforms/android-35/android.jar:$tools/core-lambda-stubs.jar" \
        -d "$stage/api"

# The shared builder signs the staged APK and verifies its signature.
bash "$root/apps/Assistant/build.sh" "$stage" "$app"
apk="$stage/JellySelectionTests.apk"
"$tools/zipalign" -c 4 "$apk"
info=$("$tools/aapt2" dump badging "$apk")
grep -Fxq "testOnly='-1'" <<<"$info"
manifest=$("$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml)
if grep -q '^uses-permission' <<<"$info" ||
    grep -Eq 'E: (uses-permission[^ ]*|permission|queries|activity-alias|service|receiver|provider) ' <<<"$manifest"; then
    echo "Unexpected permission, query or component" >&2
    exit 1
fi
grep -Eq ':targetPackage\([^)]+\)="org\.jesusos\.jellyselectiontests"' <<<"$manifest"
[[ $(grep -c 'E: activity ' <<<"$manifest") == 1 ]]
grep -Fq '=".ParcelActivity"' <<<"$manifest"
mv -T -- "$apk" "$out/JellySelectionTests.apk"
echo "Jelly selection APK and JVM checks passed"
