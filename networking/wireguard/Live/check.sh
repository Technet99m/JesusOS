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
zxing="$out/zxing-core-3.5.4.jar"
classes=$(mktemp -d "$out/packet.XXXXXXXX")
javac --release 11 -Xlint:all -Werror -d "$classes" \
    src/org/jesusos/wgmanager/Packet.java tests/org/jesusos/wgmanager/PacketTest.java
java -cp "$classes" org.jesusos.wgmanager.PacketTest
javac --release 11 -Xlint:all -Werror -classpath "$zxing" -d "$classes" \
    src/org/jesusos/wgmanager/ImportSource.java tests/org/jesusos/wgmanager/ImportSourceTest.java
java -cp "$classes:$zxing" org.jesusos.wgmanager.ImportSourceTest
javac --release 11 -Xlint:all -Werror -encoding UTF-8 -d "$classes" \
    src/org/jesusos/wgmanager/{Labels,Traffic}.java tests/org/jesusos/wgmanager/DashboardTest.java
java -cp "$classes" org.jesusos.wgmanager.DashboardTest
tools="$ANDROID_HOME/build-tools/35.0.0"
# Resolve Java APIs against Android alone, including the shared Manager sources.
platform="$ANDROID_HOME/platforms/android-35/android.jar"
mkdir "$classes/gen" "$classes/api"
"$tools/aapt2" compile --dir res -o "$classes/live.zip"
shared=(../Manager/res/{drawable,values}/*.xml ../Manager/res/layout/manager.xml)
"$tools/aapt2" compile "${shared[@]}" -o "$classes/shared.zip"
"$tools/aapt2" link -I "$platform" --manifest AndroidManifest.xml \
    --java "$classes/gen" -o "$classes/base.apk" "$classes/shared.zip" -R "$classes/live.zip" --auto-add-overlay
javac -source 8 -target 8 -Xlint:all,-options -Werror -encoding UTF-8 -proc:none \
    -classpath "$zxing" -bootclasspath "$platform:$tools/core-lambda-stubs.jar" -d "$classes/api" \
    ../{Manager,policy,profiles,store}/src/org/jesusos/wireguard/*.java \
    ../Manager/src/org/jesusos/wgmanager/{ActionRow,AndroidVault,SessionActivity}.java \
    src/org/jesusos/wgmanager/*.java "$classes/gen/org/jesusos/wgmanager/R.java"
