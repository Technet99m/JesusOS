#!/usr/bin/env bash
# Build the VPN variant separately, keeping the offline fixture permission-free.
set -euo pipefail
umask 077
cd "$(dirname "$0")"
root=$(cd ../../.. && pwd -P)
out=$(realpath "${1:?Pass an existing private output directory}")
[[ "$out/" != "$root/"* && -O "$out" ]] && (((8#$(stat -c %a "$out") & 077) == 0)) || exit 2
tools="${ANDROID_HOME:?}/build-tools/35.0.0"
stage=$(mktemp -d "$out/live.XXXXXXXX")
app=$stage/Live
mkdir -p "$app" "$app/lib/x86_64"
cp -R ../Manager/{res,src} AndroidManifest.xml "$app/"
cp -R src res assets "$app/"
# Keep the scanner offline. Only the build fetches ZXing Core, pinned by digest.
jar="$out/zxing-core-3.5.4.jar"
if [[ ! -f "$jar" ]]; then
    curl -fsSL --retry 2 https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.4/core-3.5.4.jar -o "$stage/core.jar"
    mv "$stage/core.jar" "$jar"
fi
mkdir "$app/libs"
cp "$jar" "$app/libs/core.jar"
echo "71de5d89341b5fcf5dd89da7f44e84d825d0e084cdf3ec77c9abe26b0f0ceb13  $app/libs/core.jar" | sha256sum -c -
cp ../{policy,profiles,store}/src/org/jesusos/wireguard/*.java "$app/src/org/jesusos/wireguard/"
(
    cd native
    export CC="${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin/x86_64-linux-android33-clang"
    GOOS=android GOARCH=amd64 CGO_ENABLED=1 go build -trimpath -buildmode=c-shared \
        -ldflags="-s -w -extldflags=-Wl,-z,max-page-size=16384" -o "$app/lib/x86_64/libwg.so" .
)
"$root/apps/Assistant/build.sh" "$out" "$app"
"$tools/apksigner" verify "$out/Live.apk"
"$tools/aapt2" dump badging "$out/Live.apk" >"$stage/manifest.txt"
grep -Fq "native-code: 'x86_64'" "$stage/manifest.txt"
grep -Fq "launchable-activity: name='org.jesusos.wgmanager.LiveActivity'" "$stage/manifest.txt"
