#!/usr/bin/env bash
# Explicit test variant only. Product builds never include the shell provider.
set -euo pipefail
umask 077
out=$(realpath -e "${1:?private APK directory required}")
app=$(cd "$(dirname "$0")/.." && pwd -P)
root=$(cd "$app/../.." && pwd -P)
case "$out/" in
    "$root/"*)
        echo 'Choose a private output directory outside the checkout' >&2
        exit 2
        ;;
esac
stage=$(mktemp -d "$out/phone-lab.XXXXXXXX")/PhoneAgentLab
mkdir "$stage"
cp -r "$app"/{src,res,AndroidManifest.xml} "$stage/"
cp "$app/lab/DecisionProvider.java" "$stage/src/org/jesusos/phoneagent/"
sed -i 's/android:versionCode="1"/android:versionCode="2"/; /<application /s/<application /<application android:testOnly="true" /; /<\/application>/i\        <provider android:name=".DecisionProvider" android:exported="true" android:permission="android.permission.DUMP" android:authorities="org.jesusos.phoneagent.decisions" />' "$stage/AndroidManifest.xml"
"$app/../Assistant/build.sh" "$out" "$stage"
