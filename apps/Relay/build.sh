#!/usr/bin/env bash
# Build from a fresh, pinned upstream tree outside the product checkout.
set -euo pipefail
umask 077

fork=$(cd "$(dirname "$0")" && pwd -P)
revision=6121048fa20114a8a44534ffad0758a5587be63d
case ${1:-} in
  handset)
    : "${RELAY_API_ID_FILE:?Set the absolute path to your Telegram app ID file}"
    : "${RELAY_API_HASH_FILE:?Set the absolute path to your Telegram app hash file}"
    for input in "$RELAY_API_ID_FILE" "$RELAY_API_HASH_FILE"; do
      [[ $input == /* && -f $input && -s $input ]] || {
        echo "Expected a nonempty absolute credential file" >&2
        exit 1
      }
    done
    abi=arm64-v8a
    variant=Standalone
    ;;
  emulator)
    unset RELAY_API_ID_FILE RELAY_API_HASH_FILE
    abi=x86_64
    variant=Debug
    ;;
  *)
    echo "Usage: $0 handset|emulator /absolute/new-build-directory" >&2
    exit 1
    ;;
esac
[[ $# == 2 && $2 == /* ]] || exit 1
: "${ANDROID_HOME:?Set the Android SDK directory}"
mkdir -m 700 -- "$2"
cd "$2"
git init -q
git remote add origin https://github.com/TelegramMessenger/Telegram-Android.git
git fetch --depth=1 origin "$revision"
git checkout -q --detach "$revision"
git apply --whitespace=error "$fork/relay.patch"
python3 -IB "$fork/configure.py"
git submodule update --init --recursive --depth=1 --jobs 4
bash gradlew --max-workers=8 -PrelayAbi="$abi" ":TMessagesProj_AppStandalone:assembleAfat$variant"
apk="$PWD/TMessagesProj_AppStandalone/build/outputs/apk/afat/${variant,,}/app.apk"
"$ANDROID_HOME/build-tools/36.0.0/zipalign" -c -P 16 4 "$apk"
sha256sum "$apk"
