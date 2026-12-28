#!/usr/bin/env bash
# Build alongside the other runtime helpers before product.py inventories them.
set -euo pipefail
umask 077
out=$(realpath -e -- "${1:?private staging run directory required}")
[[ -d $out && ! -e $out/phone-mcp && ! -L $out/phone-mcp ]]
cd "$(dirname "$0")"
export GOTOOLCHAIN=local GOENV=off GOWORK=off GOPROXY=off GOTELEMETRY=off
case ${JESUSOS_ARCH:-x86_64} in
x86_64) export GOARCH=amd64 ;;
arm64) export GOARCH=arm64 ;;
*) exit 1 ;;
esac
export CGO_ENABLED=0 GOOS=linux
go build -mod=readonly -buildvcs=false -trimpath -ldflags="-s -w" -o "$out/phone-mcp" .
