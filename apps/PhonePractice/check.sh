#!/usr/bin/env bash
# Check the packaged practice app, its list generator and optionally the test driver. No device needed.
set -euo pipefail
umask 077
if (($# < 1 || $# > 2)); then
    echo "Usage: $0 PhonePractice.apk [PhoneAgentTests.apk]" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
package=org.jesusos.phonepractice

fail() {
    echo "$1" >&2
    exit 1
}

signer=
for apk in "$@"; do
    digest=$("$tools/apksigner" verify --print-certs "$apk" |
        grep '^Signer #1 certificate SHA-256 digest:')
    [[ -z $signer || $signer == "$digest" ]] || fail "Sign both APKs with the same key"
    signer=$digest
    badging=$("$tools/aapt2" dump badging "$apk")
    grep -Fxq "testOnly='-1'" <<<"$badging" || fail "$apk is not marked test-only"
    if grep -q '^uses-permission' <<<"$badging"; then fail "Unexpected permission in $apk"; fi
done

badging=$("$tools/aapt2" dump badging "$1")
grep -Fq "package: name='$package'" <<<"$badging" || fail "Unexpected package"
grep -Fxq "application-label:'Phone Practice'" <<<"$badging" || fail "Unexpected launcher label"
grep -Fq "launchable-activity: name='$package.MainActivity'" <<<"$badging" ||
    fail "Missing launcher entry"
if (($# == 2)); then
    manifest=$("$tools/aapt2" dump xmltree "$2" --file AndroidManifest.xml)
    # Instrumenting the agent would stop it and its accessibility service.
    targets=$(grep ':targetPackage(' <<<"$manifest" | sed 's/.*)="\([^"]*\)".*/\1/' | sort -u)
    [[ $targets == "$(printf '%s\n' org.jesusos.phoneagenttests "$package")" ]] ||
        fail "Unexpected instrumentation target"
fi

work=$(mktemp -d "$(dirname "$1")/phone-practice-tests.XXXXXXXX")
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$work" \
    "$here/src/org/jesusos/phonepractice/Destinations.java" "$here/tests/DestinationsTest.java"
java -cp "$work" org.jesusos.phonepractice.DestinationsTest
echo "Phone Practice checks passed"
