#!/usr/bin/env bash
# Verify the SDK fixture and run the state machines on the host JVM.
set -euo pipefail
umask 077
if (($# != 1)); then
    echo "Usage: $0 PRIVATE_PATH_TO_ASSISTANT_APK" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
package=org.jesusos.assistant.fixture
"$tools/apksigner" verify "$1"
info=$("$tools/aapt2" dump badging "$1")
grep -Fq "launchable-activity: name='$package.AssistActivity'" <<<"$info"
grep -Fxq "testOnly='-1'" <<<"$info"
if grep -q '^uses-permission' <<<"$info"; then
    echo "Unexpected permission request in Assistant" >&2
    exit 1
fi
manifest=$("$tools/aapt2" dump xmltree "$1" --file AndroidManifest.xml)
grep -Fq '"android.intent.action.ASSIST"' <<<"$manifest"
grep -Eq ':protectionLevel\([^)]+\)=0x00000002$' <<<"$manifest"
grep -Eq ":permission\\([^)]+\\)=\"$package.REVIEW_FAULT\"" <<<"$manifest"
service=$(sed -n '/E: service/,/E: activity/p' <<<"$manifest")
grep -Eq ":name\\([^)]+\\)=\"\.DiagnosticService\"" <<<"$service"
grep -Eq ':exported\([^)]+\)=false$' <<<"$service"
grep -Eq ':process\([^)]+\)=":diagnostics"' <<<"$service"

classes=$(mktemp -d "$(dirname "$1")/jvm-tests.XXXXXXXX")
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$classes" \
    "$here"/src/org/jesusos/assistant/fixture/{DemoThreads,DiagnosticInbox,DiagnosticReport,DiagnosticRequest}.java \
    "$here"/tests/{DemoThreads,DiagnosticReport}Test.java
java -cp "$classes" "$package.DemoThreadsTest"
java -cp "$classes" "$package.DiagnosticReportTest"
"$here/tests/linked/check.sh" "$(dirname "$1")"
echo "Assistant APK and JVM checks passed"
