#!/usr/bin/env bash
# Inspect the actual SDK build. No emulator, bridge, sign-in or account required.
set -euo pipefail
umask 077
if (($# != 1)); then
    echo "Usage: $0 PATH_TO_DEMO_APK" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
apk=$(realpath -e "$1")
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
"$tools/apksigner" verify "$apk"
manifest=$("$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml)
grep -Fq 'package="org.jesusos.assistant.demo"' <<<"$manifest"
grep -Fq 'android.intent.action.MAIN' <<<"$manifest"
grep -Fq 'android.intent.category.LAUNCHER' <<<"$manifest"
[[ $(grep -c 'E: activity ' <<<"$manifest") == 3 ]]
[[ $(grep -c 'E: action ' <<<"$manifest") == 1 ]]
[[ $(grep -c 'android:exported.*=true' <<<"$manifest") == 1 ]]
[[ $(grep -c 'android:exported.*=false' <<<"$manifest") == 2 ]]
if grep -Eq 'E: (provider|service|receiver|activity-alias|uses-permission)' <<<"$manifest"; then
    echo "Unexpected permission or component in demo manifest" >&2
    exit 1
fi
"$tools/aapt2" dump badging "$apk" | grep "^launchable-activity: name='org.jesusos.assistant.demo.ShareActivity'"
[[ $(unzip -Z1 "$apk" | grep -c '\.dex$') == 1 ]]
dex=$(unzip -p "$apk" classes.dex | LC_ALL=C strings)
for activity in ShareActivity AssistActivity VisualActivity; do
    grep -Fq "Lorg/jesusos/assistant/demo/$activity;" <<<"$dex"
    grep -Fq 'WindowManager.LayoutParams.FLAG_SECURE' "$here/../JesusAssistant/src/org/jesusos/assistant/$activity.java"
done
if grep -Eq 'LinkedProvider|ScreenCapture|JesusVoice|MediaStore|ContentResolver|ClipboardManager|t3-thread://|getIntent$|getCharSequenceExtra|Ljava/net/(Socket|URL;)' <<<"$dex"; then
    echo "Unexpected input or transport in demo" >&2
    exit 1
fi
echo "Demo package checks passed"
