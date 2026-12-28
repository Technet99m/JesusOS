#!/usr/bin/env bash
# Check the packaged fixture, including its optional same-key companion. No device needed.
set -euo pipefail
if (($# < 1 || $# > 2)); then
    echo "Usage: $0 TestTarget.apk [Assistant.apk]" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
package=org.jesusos.testtarget
assistant=org.jesusos.assistant.fixture

signer() {
    "$tools/apksigner" verify --print-certs "$1" | grep '^Signer #1 certificate SHA-256 digest:'
}

target_signer=$(signer "$1")
info=$("$tools/aapt" dump badging "$1")
grep -Fq "launchable-activity: name='$package.MainActivity'" <<<"$info"
grep -Fxq "testOnly='-1'" <<<"$info"
permissions=$(grep '^uses-permission' <<<"$info")
if [[ $permissions != "uses-permission: name='$assistant.REVIEW_FAULT'" ]]; then
    echo "Unexpected permissions in TestTarget" >&2
    exit 1
fi
resources=$("$tools/aapt" dump resources "$1")
for id in feedback submit status visual open_comments open_protected password inject_fault review_report; do
    grep -Fq "$package:id/$id:" <<<"$resources" || {
        echo "Missing control $id" >&2
        exit 1
    }
done
unzip -p "$1" assets/comments.html | cmp - "$here/assets/comments.html"
if (($# == 2)); then
    companion_signer=$(signer "$2")
    companion=$("$tools/aapt" dump badging "$2")
    if [[ $companion != "package: name='$assistant'"* || $target_signer != "$companion_signer" ]]; then
        echo "Expected the companion app signed with the same key" >&2
        exit 1
    fi
fi
echo "Feedback Lab APK checks passed"
