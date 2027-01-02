#!/usr/bin/env bash
# Use the approved Android tree even when the Relay checkout has local edits.
set -euo pipefail
umask 077

here=$(cd "$(dirname "$0")" && pwd -P)
relay=${RELAY_SOURCE:-"$here/../../../relay"}
android=03cd5e01a5202a3bd7306a6e60bb3aa3f9b82815
if ! git -C "$relay" cat-file -e "$android^{tree}" 2>/dev/null; then
    echo "Set RELAY_SOURCE to a Relay checkout containing Android tree $android." >&2
    exit 1
fi

source_dir=$(mktemp -d)
trap 'find "$source_dir" -depth -delete' EXIT
git -C "$relay" archive "$android" | tar -x -C "$source_dir"
bash "$source_dir/build.sh" "$@"
