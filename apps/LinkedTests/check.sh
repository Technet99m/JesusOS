#!/usr/bin/env bash
# Run the request sequence on the host JVM against a loopback server, using Android's org.json.
set -euo pipefail
umask 077
if (($# != 2)); then
    echo "Usage: $0 PRIVATE_OUTPUT_DIRECTORY ANDROID_ORG_JSON_SOURCE_DIRECTORY" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
linked="$here/../Assistant/src/org/jesusos/assistant/fixture/linked"
root=$(cd "$here/../.." && pwd -P)
case "$(realpath -m "$1")/" in
    "$root/"*)
        echo "Choose a private output directory outside the checkout" >&2
        exit 2
        ;;
esac
mkdir -p "$1"
work=$(mktemp -d "$1/linked-check.XXXXXXXX")
mkdir "$work/json" "$work/classes"
for source in "$2"/*.java; do
    # Drop platform-only annotations, which have no effect at run time.
    sed -E -e '/^import (static )?(android|libcore)\./d' \
        -e 's/@(NonNull|Nullable|UnsupportedAppUsage|SystemApi\([^)]*\))//g' \
        "$source" >"$work/json/${source##*/}"
done
javac --release 11 -encoding UTF-8 -nowarn -Xlint:none -d "$work/classes" "$work"/json/*.java
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -classpath "$work/classes" \
    -d "$work/classes" \
    "$linked"/{Destination,LinkedThreads,Quote,RequestStore,T3Transport}.java \
    "$here"/src/org/jesusos/linkedtests/{HttpT3,Scenario}.java \
    "$here"/tests/org/jesusos/linkedtests/ScenarioTest.java
java -cp "$work/classes" org.jesusos.linkedtests.ScenarioTest
