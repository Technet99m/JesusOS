#!/usr/bin/env bash
# Verify the probe APK and run its round logic on the host JVM, without a network or device.
set -euo pipefail
umask 077
if (($# != 1)); then
    echo "Usage: $0 PRIVATE_PATH_TO_PROBE_APK" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
"$tools/apksigner" verify "$1"
"$tools/zipalign" -c 4 "$1"
info=$("$tools/aapt2" dump badging "$1")
grep -Fxq "testOnly='-1'" <<<"$info"
if [[ $(grep '^uses-permission' <<<"$info") != "uses-permission: name='android.permission.INTERNET'" ]]; then
    echo "Expected only the Internet permission" >&2
    exit 1
fi
manifest=$("$tools/aapt2" dump xmltree "$1" --file AndroidManifest.xml)
grep -Eq ':name\([^)]+\)="(org\.jesusos\.wgprobe)?\.Probe"' <<<"$manifest"
grep -Eq ':targetPackage\([^)]+\)="org\.jesusos\.wgprobe"' <<<"$manifest"

classes=$(mktemp -d "$(dirname "$1")/jvm-tests.XXXXXXXX")
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$classes" \
    "$here/src/org/jesusos/wgprobe/"{Check,Dns}.java "$here/tests/"{Check,Dns}Test.java
java -cp "$classes" org.jesusos.wgprobe.CheckTest
java -cp "$classes" org.jesusos.wgprobe.DnsTest
echo "Probe APK and JVM checks passed"
