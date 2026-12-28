#!/usr/bin/env bash
# Install a trusted Live build without changing its identity or reading device credentials.
set -euo pipefail
umask 077
fail() {
    echo "$*" >&2
    exit 1
}

[[ $# == 3 ]] || fail "Usage: provision.sh emulator-PORT trusted-Live.apk EXPECTED_APK_SHA256"
serial=$1
apk=$(realpath -e -- "$2")
expected=$3
[[ $serial =~ ^emulator-[0-9]+$ ]] || fail "Specify one local emulator"
[[ -f $apk && $expected =~ ^[a-fA-F0-9]{64}$ ]] || fail "Expected an APK and its SHA-256"
# Inspect and install the same bytes even if another build replaces the input.
work=$(mktemp -d)
trap 'if [[ -f $work/Live.apk ]]; then rm "$work/Live.apk"; fi; rmdir "$work"' EXIT
cp -- "$apk" "$work/Live.apk"
apk=$work/Live.apk
[[ $(sha256sum <"$apk" | cut -d' ' -f1) == "${expected,,}" ]] || fail "Wrong APK digest"

tools=${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0
package=org.jesusos.wgmanager
key=jesusos_wireguard_signer_sha256
# Pin only the signing certificate from the independently verified local artifact.
certs=$("$tools/apksigner" verify --print-certs "$apk")
pin=$(sed -nE 's/^Signer #[0-9]+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$/\1/p' <<<"$certs")
[[ $pin =~ ^[a-fA-F0-9]{64}$ ]] || fail "Expected exactly one signer"
badging=$("$tools/aapt2" dump badging "$apk")
[[ $badging == "package: name='$package'"* ]] || fail "Wrong manager package"
manifest=$("$tools/aapt2" dump xmltree --file AndroidManifest.xml "$apk")
for value in .LiveActivity .TunnelService "$package.action.IMPORT_FILE" "$package.action.IMPORT_QR"; do
    [[ $manifest == *"$value"'"'* ]] || fail "Missing manager contract entry: $value"
done

device() {
    "$ANDROID_HOME/platform-tools/adb" -s "$serial" "$@"
}
[[ $(device shell getprop ro.boot.qemu) == 1 ]] || fail "Expected an emulator"
[[ $(device shell getprop ro.product.device) == emu64x ]] || fail "Expected emu64x"
[[ $(device shell getprop ro.build.type) == userdebug ]] || fail "Expected userdebug"
user=$(device shell am get-current-user)
[[ $user =~ ^[0-9]+$ ]] || fail "Unknown Android user"
previous=$(device shell settings --user "$user" get secure "$key")
[[ $previous == null || ${previous,,} == "${pin,,}" ]] || fail "Refusing to replace a different signer"
device install --user "$user" -r -t "$apk"
device shell settings --user "$user" put secure "$key" "$pin"
[[ $(device shell settings --user "$user" get secure "$key") == "$pin" ]] || fail "Pin was not saved"
echo "WireGuard manager installed for user $user. Reopen Settings > Network & internet > VPN."
