#!/usr/bin/env bash
# Verify a signed A/B package and replay it into temporary partition files.
set -euo pipefail
umask 077

if (( $# < 3 || $# > 4 )); then
  echo "usage: verify.sh RELEASE_CERT PACKAGE TARGET_FILES [SOURCE_TARGET_FILES]" >&2
  exit 2
fi
cert=$1
package=$2
target=$3
work=$(mktemp -d "${TMPDIR:-/tmp}/ota-check.XXXXXXXX")
trap 'rm -- "$work"/{payload.bin,partitions,verified,replay.log} 2>/dev/null || true; rmdir "$work"' EXIT
check_ota_package_signature "$cert" "$package"
metadata=$(unzip -p "$package" META-INF/com/android/metadata)
if grep -q '^pre-build-incremental=' <<<"$metadata"; then
  [[ $# == 4 ]] || { echo "Delta requires source target-files" >&2; exit 1; }
else
  [[ $# == 3 ]] || { echo "Full package does not use source target-files" >&2; exit 1; }
fi
unzip -p "$package" payload.bin > "$work/payload.bin"
args=(--payload "$work/payload.bin" --target_image "$target")
if (( $# == 4 )); then
  args+=(--source_image "$4")
fi
unzip -p "$target" META/ab_partitions.txt | LC_ALL=C sort -u > "$work/partitions"
test -s "$work/partitions"
# The platform verifier can ignore generator errors. Require an explicit
# byte-for-byte match for every expected partition, even on a zero exit.
if ! brillo_update_payload verify "${args[@]}" </dev/null > "$work/replay.log" 2>&1; then
  tail -30 "$work/replay.log" >&2
  exit 1
fi
sed -n 's/^The new partition (\([[:alnum:]_-]*\)) is valid\.$/\1/p' "$work/replay.log" | LC_ALL=C sort > "$work/verified"
diff -u "$work/partitions" "$work/verified"
echo "Verified package, payload and $(wc -l < "$work/verified") reconstructed partitions."
