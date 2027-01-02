#!/usr/bin/env bash
# Use the approved Android tree even when the Telex checkout has local edits.
set -euo pipefail
umask 077

here=$(cd "$(dirname "$0")" && pwd -P)
telex=${RELAY_SOURCE:-"$here/../../../telex"}
if [[ -z ${RELAY_SOURCE:-} && ! -d $telex ]]; then
    telex="$here/../../../relay"
fi
android=c9c084783c1da2d8d39905ca6539cc00546cceda
if ! git -C "$telex" cat-file -e "$android^{tree}" 2>/dev/null; then
    echo "Set RELAY_SOURCE to a Telex checkout containing Android tree $android." >&2
    exit 1
fi

source_dir=$(mktemp -d)
trap 'find "$source_dir" -depth -delete' EXIT
git -C "$telex" archive "$android" | tar -x -C "$source_dir"
bash "$source_dir/build.sh" "$@"
