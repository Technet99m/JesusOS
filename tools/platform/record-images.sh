#!/usr/bin/env bash
# Run only after a successful phone build, before starting another writer.
set -euo pipefail
umask 077
[[ $# == 3 ]] || {
  echo "Usage: record-images.sh PLATFORM PRODUCT_OUT EXISTING_BUILD_EVIDENCE" >&2
  exit 2
}
platform=$(realpath -e -- "$1")
product=$(realpath -e -- "$2")
evidence=$(realpath -e -- "$3")
[[ -f $evidence/manifest.commit && -f $evidence/target && -d $platform/vendor ]] || exit 2
set -o noclobber
(
  cd "$product"
  sha256sum system-qemu.img vendor-qemu.img ramdisk-qemu.img kernel-ranchu
) >"$evidence/images.sha256"
if [[ -d $platform/vendor/extra ]]; then
  (
    cd "$platform"
    find vendor/extra -type f -print0 | LC_ALL=C sort -z | xargs -r -0 sha256sum
  ) >"$evidence/extra.sha256"
  sha256sum <"$evidence/extra.sha256" >"$evidence/extra.digest"
else
  echo absent >"$evidence/extra.digest"
fi
