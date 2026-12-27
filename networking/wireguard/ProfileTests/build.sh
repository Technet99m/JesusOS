#!/usr/bin/env bash
# Stage the unmodified library with these tests, run them on the JVM, then package the APK.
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
        echo "Choose a private output directory outside the checkout" >&2
        exit 2
        ;;
esac
sdk=${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with platform 35 and build-tools 35.0.0}
tools="$sdk/build-tools/35.0.0"

mkdir -p "$out"
stage=$(mktemp -d "$out/stage.XXXXXXXX")
# The packaging script names the APK after this directory.
app="$stage/ProfileTests"
java="$app/src/org/jesusos/wireguard"
mkdir -p "$java" "$stage/api" "$stage/jvm"
cp "$here/AndroidManifest.xml" "$app/"
cp "$here"/../policy/src/org/jesusos/wireguard/*.java \
    "$here"/../profiles/src/org/jesusos/wireguard/*.java \
    "$here"/../store/src/org/jesusos/wireguard/*.java \
    "$here"/../profiles/tests/org/jesusos/wireguard/FakeBackend.java \
    "$here"/src/org/jesusos/wireguard/*.java "$java/"

# The packaging script takes java.* from the JDK, which would hide calls that Android lacks.
# Compile against the SDK stubs alone to catch them. These classes are discarded.
javac -source 8 -target 8 -encoding UTF-8 -Xlint:-options -proc:none \
    -bootclasspath "$sdk/platforms/android-35/android.jar:$tools/core-lambda-stubs.jar" \
    -d "$stage/api" "$java"/*.java

portable=()
for source in "$java"/*.java; do
    case "${source##*/}" in
        # These need Android and run only on a device.
        ProfileTests.java | IsolationTests.java | ProfileStore.java | StoreChecks.java) ;;
        *) portable+=("$source") ;;
    esac
done
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$stage/jvm" "${portable[@]}"
java -cp "$stage/jvm" org.jesusos.wireguard.ProfileChecks

"$root/apps/Assistant/build.sh" "$out" "$app"

apk="$out/ProfileTests.apk"
"$tools/zipalign" -c 4 "$apk"
info=$("$tools/aapt2" dump badging "$apk")
grep -Fxq "testOnly='-1'" <<<"$info"
if grep -q '^uses-permission' <<<"$info"; then
    echo "Expected no permissions" >&2
    exit 1
fi
manifest=$("$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml)
for runner in ProfileTests IsolationTests; do
    grep -Eq ":name\([^)]+\)=\"org\.jesusos\.wireguard\.$runner\"" <<<"$manifest"
done
# Both runners, and nothing else, must target this package.
[[ $(grep -Ec 'E: instrumentation ' <<<"$manifest") == 2 ]]
[[ $(grep -Ec ':targetPackage\([^)]+\)="org\.jesusos\.profiletests"' <<<"$manifest") == 2 ]]
echo "Profile test APK checks passed"
