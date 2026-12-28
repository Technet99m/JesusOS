#!/usr/bin/env bash
# Build and check both variants with one signing key that lasts only for this run.
set -euo pipefail
umask 077
if (($# != 1)); then
    echo "Usage: $0 PRIVATE_OUTPUT_DIRECTORY" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
root=$(cd "$here/../.." && pwd -P)
out=$(realpath -m -- "$1")
case "$out/" in
    "$root/"*)
        echo "Choose a private output directory outside the checkout" >&2
        exit 2
        ;;
esac
tools="${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with platform 35 and build-tools 35.0.0}/build-tools/35.0.0"

mkdir -p "$out"
stage=$(mktemp -d "$out/stage.XXXXXXXX")
forget_key() {
    local file
    for file in "$stage/fixture.p12" "$stage/fixture.pass"; do
        if [[ -e $file ]]; then rm "$file"; fi
    done
}
trap forget_key EXIT

expect() {
    if ! grep -Eq -- "$1" <<<"$2"; then
        echo "$variant APK check failed, expected: $1" >&2
        exit 1
    fi
}

build() {
    variant=$1
    local code=$2 result=$3
    # The shared builder names the APK after this directory.
    local app="$stage/$variant" apk="$stage/$variant.apk"
    mkdir "$app"
    cp -R "$here/res" "$here/src" "$app/"
    cp "$here/variants/$variant.xml" "$app/res/values/variant.xml"
    sed -e "s/versionCode=\"1\"/versionCode=\"$code\"/" \
        -e "s/versionName=\"failing\"/versionName=\"$variant\"/" \
        "$here/AndroidManifest.xml" >"$app/AndroidManifest.xml"
    # The shared builder makes a key on the first call, reuses it and verifies the signature.
    bash "$root/apps/Assistant/build.sh" "$stage" "$app"

    "$tools/zipalign" -c 4 "$apk"
    local info manifest resources
    info=$("$tools/aapt2" dump badging "$apk")
    manifest=$("$tools/aapt2" dump xmltree "$apk" --file AndroidManifest.xml)
    resources=$("$tools/aapt2" dump resources "$apk")
    expect "^package: name='org\.jesusos\.testparcel' versionCode='$code' versionName='$variant'" "$info"
    expect "^testOnly='-1'$" "$info"
    expect "^launchable-activity: name='org\.jesusos\.testparcel\.MainActivity'" "$info"
    expect ' id/track$' "$resources"
    expect ' id/status$' "$resources"
    expect '"Ready"$' "$resources"
    expect '"Track"$' "$resources"
    expect "\"$result\"$" "$resources"
    if grep -Eq 'E: (uses-permission[^ ]*|permission|queries|activity-alias|service|receiver|provider) ' <<<"$manifest" ||
        [[ $(grep -c 'E: activity ' <<<"$manifest") != 1 ]]; then
        echo "Unexpected permission, query or component" >&2
        exit 1
    fi
}

signer() {
    "$tools/apksigner" verify --print-certs "$1" | grep -F 'certificate SHA-256 digest:'
}

build failing 1 Pending
build fixed 2 Delivered
failing_signer=$(signer "$stage/failing.apk")
fixed_signer=$(signer "$stage/fixed.apk")
if [[ $failing_signer != "$fixed_signer" ]]; then
    echo "The variants have different signing certificates" >&2
    exit 1
fi

mv -T -- "$stage/failing.apk" "$out/failing.apk"
mv -T -- "$stage/fixed.apk" "$out/fixed.apk"
echo "Both parcel APKs passed the static checks"
echo "$fixed_signer"
sha256sum "$out/failing.apk" "$out/fixed.apk"
