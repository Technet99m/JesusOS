#!/usr/bin/env bash
# Check the packaged Phone Use demo and run its state machine tests on the host. No device needed.
set -euo pipefail
umask 077
if (($# != 3)); then
    echo "Usage: $0 PhoneUse.apk TestTarget.apk PhoneUseTests.apk" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
lab=$(cd "$here/../TestTarget" && pwd -P)
sdk=${ANDROID_HOME:?Set ANDROID_HOME}
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"
bridge_permission=org.jesusos.testtarget.PHONE_USE

fail() {
    echo "$1" >&2
    exit 1
}

signer=
for apk in "$@"; do
    digest=$("$tools/apksigner" verify --print-certs "$apk" |
        grep '^Signer #1 certificate SHA-256 digest:')
    [[ -z $signer || $signer == "$digest" ]] || fail "Sign all three APKs with the same key"
    signer=$digest
    badging=$("$tools/aapt2" dump badging "$apk")
    grep -Fxq "testOnly='-1'" <<<"$badging" || fail "$apk is not marked test-only"
done

permissions=$("$tools/aapt2" dump badging "$1" | sed -n "s/^uses-permission: name='\(.*\)'.*/\1/p" | sort)
expected=$(printf '%s\n' android.permission.FOREGROUND_SERVICE \
    android.permission.POST_NOTIFICATIONS "$bridge_permission" | sort)
[[ $permissions == "$expected" ]] || fail "Unexpected permissions in Phone Use"
if "$tools/aapt2" dump badging "$3" | grep -q '^uses-permission'; then
    fail "Unexpected permission in the test runner"
fi
for apk in "$1" "$2"; do
    if "$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml |
        grep -Eq 'BIND_ACCESSIBILITY_SERVICE|sharedUserId'; then
        fail "Unexpected privileged declaration in $apk"
    fi
done
manifest=$("$tools/aapt2" dump xmltree "$2" --file AndroidManifest.xml)
grep -A2 -E ":name\\([^)]+\\)=\"$bridge_permission\"" <<<"$manifest" |
    grep -Eq ':protectionLevel\([^)]+\)=0x0*2$' || fail "The bridge permission is not signature-only"
grep -Eq ":permission\\([^)]+\\)=\"$bridge_permission\"" <<<"$manifest" ||
    fail "The bridge service is not protected"

# The two apps share no code, so compare their copies of the message numbers.
messages() {
    grep -E 'private static final int [A-Z]+ = [0-9]+;' "$1"
}
[[ $(messages "$here/src/org/jesusos/phoneuse/ControlService.java") == $(messages "$lab/src/org/jesusos/testtarget/PhoneUseBridge.java") ]] ||
    fail "Phone Use and Feedback Lab disagree on the bridge messages"

work=$(mktemp -d "$(dirname "$1")/phone-use-tests.XXXXXXXX")
mkdir "$work/gen" "$work/session" "$work/bridge"
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$work/session" \
    "$here/src/org/jesusos/phoneuse/Session.java" "$here/tests/SessionTest.java"
java -cp "$work/session" org.jesusos.phoneuse.SessionTest
"$tools/aapt2" compile --dir "$lab/res" -o "$work/resources.zip"
"$tools/aapt2" link -I "$platform" --manifest "$lab/AndroidManifest.xml" \
    --java "$work/gen" -o "$work/unused.apk" "$work/resources.zip"
mapfile -d '' sources < <(find "$lab/src" "$work/gen" -name '*.java' -print0)
javac --release 11 -encoding UTF-8 -classpath "$platform" -d "$work/bridge" \
    "${sources[@]}" "$here/tests/BridgeGateTest.java"
java -cp "$work/bridge" org.jesusos.testtarget.BridgeGateTest
echo "Phone Use APK and JVM checks passed"
