#!/usr/bin/env bash
# Check the chat file picker on the host JVM. No device is used.
set -euo pipefail
umask 077
if (($# != 3)); then
    echo "Usage: $0 SDK_ANDROID_JAR ROBOLECTRIC_ANDROID_ALL_JAR PRIVATE_OUTPUT_DIRECTORY" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
mkdir -p "$3"
classes=$(mktemp -d "$3/chat-files.XXXXXXXX")
mkdir "$classes/app" "$classes/tests"
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -classpath "$1" -d "$classes/app" \
    "$here/../../src/org/jesusos/assistant/ChatFiles.java"
# The Robolectric jar holds real Android classes, including Uri, Intent and ClipData.
javac --release 11 -encoding UTF-8 -Xlint:all,-classfile,-deprecation -Werror \
    -classpath "$classes/app:$2" -d "$classes/tests" "$here/ChatFilesTest.java"
java -cp "$classes/app:$classes/tests:$2" org.jesusos.assistant.ChatFilesTest
