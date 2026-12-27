#!/usr/bin/env bash
# Run the host tests and check the packaged fixture. No device needed.
set -euo pipefail
if (($# != 1)); then
    echo "Usage: $0 DraftBox.apk" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
package=org.jesusos.draftbox

work=$(mktemp -d)
echo "Test files: $work" >&2
mkdir "$work/classes" "$work/files"
src="$here/src/org/jesusos/draftbox"
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$work/classes" \
    "$src/Recipient.java" "$src/Drafts.java" "$src/SavedDrafts.java" \
    "$here/tests/org/jesusos/draftbox/DraftsTest.java"
java -cp "$work/classes" "$package.DraftsTest" "$work/files"

"$tools/apksigner" verify "$1"
info=$("$tools/aapt" dump badging "$1")
grep -Fq "package: name='$package'" <<<"$info"
grep -Fq "launchable-activity: name='$package.MainActivity'" <<<"$info"
grep -Fxq "testOnly='-1'" <<<"$info"
permissions=$("$tools/aapt" dump permissions "$1")
if [[ $permissions != "package: $package" ]]; then
    echo "Draft Box must not request or define permissions" >&2
    exit 1
fi
resources=$("$tools/aapt" dump resources "$1")
[[ $(grep -Fc 'android:id="@+id/incoming"' "$here/res/layout/compose.xml") == 1 ]]
for id in recipients recipient name preview to incoming message; do
    grep -Fq "$package:id/$id:" <<<"$resources" || {
        echo "Missing control $id" >&2
        exit 1
    }
done
echo "Draft Box checks passed"
