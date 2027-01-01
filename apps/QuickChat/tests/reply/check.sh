#!/usr/bin/env bash
# Use the classes.jar produced by apps/Assistant/build.sh for JesusAssistant.
set -euo pipefail
umask 077
if (($# != 3)); then
    echo "Usage: $0 APP_CLASSES_JAR ROBOLECTRIC_ANDROID_ALL_JAR PRIVATE_OUTPUT_DIRECTORY" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
mkdir -p "$3"
classes=$(mktemp -d "$3/reply-stream.XXXXXXXX")
javac --release 11 -encoding UTF-8 -Xlint:all,-classfile,-deprecation -Werror \
    -classpath "$1:$2" -d "$classes" "$here/ReplyStreamTest.java"
java -cp "$classes:$1:$2" org.jesusos.assistant.ReplyStreamTest "$here/answers.jsonl"
