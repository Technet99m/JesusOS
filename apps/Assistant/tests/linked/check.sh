#!/usr/bin/env bash
# Run the linked-thread tests on the host JVM against a simulated T3 host.
set -euo pipefail
umask 077
if (($# != 1)); then
    echo "Usage: $0 PRIVATE_OUTPUT_DIRECTORY" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
platform="${ANDROID_HOME:?Set ANDROID_HOME}/platforms/android-35/android.jar"
mkdir -p "$1"
classes=$(mktemp -d "$1/linked-tests.XXXXXXXX")
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -classpath "$platform" -d "$classes" \
    "$here"/../../src/org/jesusos/assistant/fixture/linked/*.java "$here"/*.java
# android.jar supplies interfaces only. No Android code runs here.
java -cp "$classes:$platform" org.jesusos.assistant.fixture.linked.LinkedThreadsTest
