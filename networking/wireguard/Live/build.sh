#!/usr/bin/env bash
# Build the VPN variant separately, keeping the offline fixture permission-free.
set -euo pipefail
umask 077
cd "$(dirname "$0")"
root=$(cd ../../.. && pwd -P)
out=$(realpath "${1:?Pass an existing private output directory}")
[[ "$out/" != "$root/"* && -O "$out" ]] && (((8#$(stat -c %a "$out") & 077) == 0)) || exit 2
abi=${WG_ABI:-x86_64}
case "$abi" in
    x86_64) arch=amd64; target=x86_64 ;;
    arm64-v8a) arch=arm64; target=aarch64 ;;
    *) echo "Unsupported WireGuard ABI: $abi" >&2; exit 2 ;;
esac
stage=$(mktemp -d "$out/live.XXXXXXXX")
app=$stage/Live
mkdir -p "$app/lib/$abi"
cp -R ../Manager/{res,src} AndroidManifest.xml "$app/"
cp -R src res assets "$app/"
# The offline fixture's own screen stays out of the live app.
rm "$app/src/org/jesusos/wgmanager/ManagerActivity.java" "$app/res/layout/profile.xml"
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
    export CC="${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin/${target}-linux-android33-clang"
    GOOS=android GOARCH="$arch" CGO_ENABLED=1 go build -buildvcs=false -trimpath -buildmode=c-shared \
        -ldflags="-s -w -extldflags=-Wl,-soname,libwg.so,-z,defs,-z,max-page-size=16384" -o "$stage/libwg.so" .
)
# Keep the c-shared header out of the APK.
mv "$stage/libwg.so" "$app/lib/$abi/"
"$root/apps/Assistant/build.sh" "$out" "$app"
./verify-apk.sh "$abi" "$out/Live.apk"
