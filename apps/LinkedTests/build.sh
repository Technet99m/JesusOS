#!/usr/bin/env bash
# Stage the unmodified linked-thread sources with this runner, then package and check the APK.
set -euo pipefail
umask 077
if (($# != 1)); then
    echo "Usage: $0 PRIVATE_OUTPUT_DIRECTORY" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
root=$(cd "$here/../.." && pwd -P)
out=$(realpath -m "$1")
case "$out/" in
    "$root/"*)
        echo "Choose a private output directory outside the checkout" >&2
        exit 2
        ;;
esac
sdk=${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with platform 35 and build-tools 35.0.0}
tools="$sdk/build-tools/35.0.0"

mkdir -p "$out"
stage=$(mktemp -d "$out/stage.XXXXXXXX")
# The packaging script names the APK after this directory.
app="$stage/LinkedTests"
linked=org/jesusos/assistant/fixture/linked
mkdir "$app" "$stage/api"
cp -R "$here/AndroidManifest.xml" "$here/res" "$here/src" "$app/"
cp "$root/apps/Assistant/src/$linked"/*.java "$app/src/$linked/"

# The packaging script takes java.* from the JDK, which would hide calls that Android lacks.
# Compile against the SDK stubs alone to catch them. These classes are discarded.
find "$app/src" -name '*.java' -print0 |
    xargs -0 javac -source 8 -target 8 -encoding UTF-8 -Xlint:-options -proc:none \
        -bootclasspath "$sdk/platforms/android-35/android.jar:$tools/core-lambda-stubs.jar" \
        -d "$stage/api"

bash "$root/apps/Assistant/build.sh" "$stage" "$app"

apk="$stage/LinkedTests.apk"
"$tools/zipalign" -c 4 "$apk"
info=$("$tools/aapt2" dump badging "$apk")
grep -Fxq "testOnly='-1'" <<<"$info"
[[ $(grep '^uses-permission' <<<"$info") == "uses-permission: name='android.permission.INTERNET'" ]]
manifest=$("$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml)
if grep -Eq 'E: (activity|activity-alias|service|receiver|provider) ' <<<"$manifest"; then
    echo "Expected no app components" >&2
    exit 1
fi
grep -Eq ':targetPackage\([^)]+\)="org\.jesusos\.linkedtests"' <<<"$manifest"
mv -T -- "$apk" "$out/LinkedTests.apk"
echo "Linked test APK checks passed"
