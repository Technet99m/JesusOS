#!/usr/bin/env bash
# Run in a freshly synced default.xml checkout, from a fresh Bash process.
# Android's envsetup and breakfast rely on unset variables and nonzero probes.
#
# Bash reads scripts incrementally. The braces make it parse this whole file
# before running anything, and the final exit stops it reading any further, so
# an in-place edit during a long build cannot change what runs.
{
  set -o pipefail

  fail() {
    echo "$*" >&2
    exit 1
  }

  [[ $# == 1 ]] || fail "Usage: build-phone.sh PRIVATE_EVIDENCE_PARENT"
  jobs=${JOBS:-4}
  [[ $jobs =~ ^[1-9][0-9]*$ ]] || fail "JOBS must be a positive integer"
  [[ -f build/envsetup.sh && -f vendor/lineage/build/target/product/lineage_sdk_phone_x86_64.mk ]] ||
    fail "Run from the root of the synced LineageOS platform"
  # Pin the staged product across lunch, both m invocations and evidence capture.
  [[ ! -L vendor ]] || fail "Use a real vendor directory"
  exec 9<vendor || fail "Cannot open vendor directory"
  flock -sn 9 || fail "Product staging in progress"
  command -v repo >/dev/null || fail "Add Repo to your PATH"
  [[ -s prebuilts/qemu-kernel/x86_64/6.12/kernel-6.12 ]] || fail "Missing emulator kernel"
  webview=external/chromium-webview/prebuilt/x86_64/webview.apk
  [[ -f $webview && $(head -c 2 "$webview") == PK ]] || fail "Missing WebView APK. Check Git LFS and sync again"

  platform=$(pwd -P) || exit 1
  helper=$(realpath -e -- "$(dirname "$0")/record-images.sh") || exit 1
  parent=$(realpath -m -- "$1") || exit 1
  case "$parent/" in
  "$(pwd -P)/"* | "$(realpath "$(dirname "$0")/../..")/"*) fail "Keep evidence outside both source trees" ;;
  esac
  mkdir -p -- "$parent" || exit 1
  run=$(mktemp -d "$parent/phone-$(date -u +%Y%m%dT%H%M%SZ)-XXXXXX") || exit 1
  echo "Build evidence in $run"
  # The helper runs hours from now. Use and keep the version present at the start.
  record=$run/record-images.sh
  { cp -- "$helper" "$record" && cmp -- "$helper" "$record"; } ||
    fail "Cannot snapshot $helper"

  build_phone() {
    date -u
    git -C .repo/manifests rev-parse HEAD >"$run/manifest.commit" || return 1
    repo manifest -r -o "$run/resolved.xml" || return 1
    unset TARGET_PRODUCT TARGET_RELEASE TARGET_BUILD_VARIANT ANDROID_PRODUCT_OUT
    # shellcheck disable=SC1091
    source build/envsetup.sh || return 1
    breakfast sdk_phone_x86_64 userdebug || return 1
    # Some lunch implementations return success after a failed product lookup.
    [[ $TARGET_PRODUCT == lineage_sdk_phone_x86_64 && $TARGET_BUILD_VARIANT == userdebug &&
      -n $TARGET_RELEASE && ${ANDROID_PRODUCT_OUT##*/} == emu64x ]] ||
      fail "Wrong or incomplete phone target. Aborting before m"
    printf '%s\n' "$TARGET_PRODUCT-$TARGET_RELEASE-$TARGET_BUILD_VARIANT" "$ANDROID_PRODUCT_OUT" >"$run/target" || return 1
    m -j"$jobs" nothing || return 1
    m -j"$jobs" || return 1
    local image
    for image in system-qemu.img vendor-qemu.img ramdisk-qemu.img kernel-ranchu; do
      [[ -s $ANDROID_PRODUCT_OUT/$image ]] || fail "Build did not produce $image"
    done
    bash "$record" "$platform" "$ANDROID_PRODUCT_OUT" "$run" || fail "Image recording failed"
    [[ -s $run/images.sha256 && -s $run/extra.digest ]] || fail "Image recording is incomplete"
    cp "$ANDROID_PRODUCT_OUT/build_fingerprint-$TARGET_PRODUCT.txt" "$run/fingerprint.txt" || return 1
    date -u
  }

  time build_phone 2>&1 | tee "$run/build.log"
  exit
}
