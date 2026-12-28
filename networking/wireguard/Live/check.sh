#!/usr/bin/env bash
set -euo pipefail
umask 077
cd "$(dirname "$0")"
out=$(realpath "${1:?Pass an existing private directory outside the checkout}")
./build.sh "$out"
(
    cd native
    go mod verify
    go vet ./...
    go test -race -count=1 -timeout 30s ./...
    test -z "$(gofmt -l .)"
)
classes=$(mktemp -d "$out/packet.XXXXXXXX")
javac --release 11 -Xlint:all -Werror -d "$classes" \
    src/org/jesusos/wgmanager/Packet.java tests/org/jesusos/wgmanager/PacketTest.java
java -cp "$classes" org.jesusos.wgmanager.PacketTest
tools="$ANDROID_HOME/build-tools/35.0.0"
"$tools/zipalign" -c 4 "$out/Live.apk"
"$tools/aapt2" dump xmltree "$out/Live.apk" --file AndroidManifest.xml >"$classes/manifest"
grep -Eq ':testOnly\([^)]+\)=true' "$classes/manifest"
grep -Eq ':allowBackup\([^)]+\)=false' "$classes/manifest"
grep -Fq 'android.permission.BIND_VPN_SERVICE' "$classes/manifest"
[[ $(grep -c 'E: service ' "$classes/manifest") == 1 ]]
if grep -Eq 'E: (provider|receiver|instrumentation)' "$classes/manifest"; then exit 1; fi
