#!/usr/bin/env bash
# Compile and run the JVM tests. Uses no network, devices or privileged operations.
set -euo pipefail
umask 077
if (($# != 1)); then
    echo "Usage: $0 PRIVATE_SCRATCH_DIRECTORY" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
classes=$(mktemp -d "$1/classes.XXXXXXXX")
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$classes" \
    "$here"/../policy/src/org/jesusos/wireguard/{NumericIp,TunnelPolicy}.java \
    "$here"/src/org/jesusos/wireguard/*.java \
    "$here"/tests/org/jesusos/wireguard/*.java
java -cp "$classes" org.jesusos.wireguard.TunnelProfileTest
java -cp "$classes" org.jesusos.wireguard.TunnelControllerTest
