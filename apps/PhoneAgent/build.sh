#!/usr/bin/env bash
# SDK fixture for x86_64, or an offline ARM64 packaging check. Images use Android.bp.
set -euo pipefail
umask 077
case ${JESUSOS_ARCH:-x86_64} in
    x86_64)
        abi=x86_64
        target=x86_64-linux-android34
        ;;
    arm64)
        abi=arm64-v8a
        target=aarch64-linux-android34
        ;;
    *)
        echo 'Expected JESUSOS_ARCH x86_64 or arm64' >&2
        exit 2
        ;;
esac
out=$(realpath -m "${1:?private APK directory required}")
here=$(cd "$(dirname "$0")" && pwd -P)
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
clang=${PHONE_CLANG:-"${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}/toolchains/llvm/prebuilt/linux-x86_64/bin/clang"}
sysroot=${PHONE_SYSROOT:-"$(dirname "$clang")/../sysroot"}
"$here/../Assistant/build.sh" "$out" "$here" >/dev/null
work=$(mktemp -d "$out/peer.XXXXXXXX")
lib="lib/$abi/libjesus_phone_peer.so"
mkdir -p "$work/lib/$abi"
"$clang" --target="$target" --sysroot="$sysroot" -fuse-ld=lld \
    -fPIC -fvisibility=hidden -O2 -Wall -Wextra -Werror -shared -nostdlib \
    -Wl,-soname,libjesus_phone_peer.so,-z,defs,-z,relro,-z,now,-z,max-page-size=16384 \
    "$here/native/peer.c" -lc -o "$work/$lib"
cp "$out/PhoneAgent.apk" "$work/with-peer.apk"
jar --update --no-compress --file "$work/with-peer.apk" -C "$work" "$lib"
"$tools/zipalign" -P 16 4 "$work/with-peer.apk" "$work/aligned.apk"
"$tools/apksigner" sign --ks "$out/fixture.p12" --ks-pass "file:$out/fixture.pass" \
    --v4-signing-enabled false --out "$out/PhoneAgent.apk" "$work/aligned.apk"
"$tools/apksigner" verify "$out/PhoneAgent.apk"
echo "$out/PhoneAgent.apk"
