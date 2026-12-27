#!/usr/bin/env bash
# Prepare a new offline test kit outside the checkout. Pass only trusted inputs.
set -euo pipefail
umask 077
here=$(cd "$(dirname "$0")" && pwd -P)
root=${JESUSOS_LOCAL:-/root/dev/JesusOS-local}
[[ $root == /* && $# == 3 ]] || {
  echo "Usage: stage.sh PHONE_KIT DEBUG_KIT NEW_DIRECTORY" >&2
  exit 2
}
out=$3
mkdir -m 700 -- "$out"
out=$(realpath -e "$out")
mkdir -p "$root"/{tmp,cache,gopath,tools-home}
export TMPDIR=$root/tmp HOME=$root/tools-home GOCACHE=$root/cache GOPATH=$root/gopath
export GOTOOLCHAIN=local GOTELEMETRY=off GOENV=off GOPROXY=off CGO_ENABLED=0 GOOS=linux GOARCH=amd64
bash "$here/artifacts.sh" fetch
(cd "$root/rootfs-work/out" && sha256sum -c SHA256SUMS)
install -m 600 "$root/rootfs-work/out/base.tar" "$out/base.tar"
tar --format=gnu --sort=name --numeric-owner --owner=0 --group=0 --mtime='@1798070400' \
  -C "$root" -cf "$out/bin.tar" bin/{t3,codex,codex-code-mode-host,codex-resources,rg,lib,client,node_modules,resource-monitor}
gcc -std=c11 -O2 -static -Wall -Wextra -Werror "$here/enter.c" -o "$out/enter"
for cmd in probe offline t3check; do
  go build -buildvcs=false -trimpath -ldflags="-s -w" -o "$out/$cmd" "$here/$cmd.go"
done
install -m 600 "$here/guest-check.sh" "$out/guest-check"
install -m 600 "$1"/{PhoneAgent.apk,phone-mcp} "$2/DebugSettingsTests.apk" "$out/"
(cd "$out" && sha256sum ./* >SHA256SUMS)
