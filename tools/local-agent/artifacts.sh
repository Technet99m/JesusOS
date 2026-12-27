#!/usr/bin/env bash
# Fetch, verify and stage the pinned x86_64 Linux T3 Code and Codex executables.
# Never runs them, never reads host configuration and never replaces or deletes a
# staged file. See ARTIFACTS.md.
#
# Usage: artifacts.sh [fetch|check]   (default: fetch, which also checks)
set -euo pipefail

root=${JESUSOS_LOCAL:-/root/dev/JesusOS-local}
work=$root/artifact-work
bin=$root/bin

t3_name=t3-0.1.18-linux-x64
t3_url=https://github.com/pingdotgg/t3code/releases/download/v0.1.18/$t3_name.tar.gz
t3_sha=f0e117ca1fd9319a6161db432f99db7f51ef26d59e1efdb5dd3001eab97f75b2
codex_name=codex-package-x86_64-unknown-linux-musl
codex_url=https://github.com/openai/codex/releases/download/rust-v0.180.0/$codex_name.tar.gz
codex_sha=2cb8bcc392ab7d5a18e767bbd7350fbd88d499ada25d6ba7baaf33dc10b70cb2

# SHA-256 of each staged executable, relative to bin/.
pins='50835c62e81c30aa7b340d45792f1a5c91dfb29b188db2f5bb3f67505f884193  t3
046cfe6da4cb02263537141873d63f8a7b457062aabc4a47d99a08c37ccec51b  codex
9bfdaf2e6b076332cef23bc463e7546688400a5cb2ea9ccce45d31c0be907012  codex-code-mode-host
a60f4ad2206cb0234c077d9789231fd8a0f9895ff2e2dbbb3d2c944dc14b2613  rg
91a245ea678a7ae642f383a22576c3c476d0d6d3e2321a553f3ed8d4d487ed74  codex-resources/bwrap'

fail() {
  echo "$*" >&2
  exit 1
}

# archive NAME URL SHA: leaves the verified, unpacked archive in $work/$name.
archive() {
  local name=$1 url=$2 sha=$3 file=$work/dl/$1.tar.gz partial
  if [[ ! -e $file ]]; then
    partial=$(mktemp "$work/dl/$name.XXXXXX")
    curl -fsSL --proto '=https' --proto-redir '=https' -o "$partial" "$url"
    echo "$sha  $partial" | sha256sum -c --quiet || fail "Bad download kept at $partial"
    mv -n "$partial" "$file"
  fi
  echo "$sha  $file" | sha256sum -c --quiet || fail "Hash mismatch: $file"
  if [[ ! -e $work/$name ]]; then
    partial=$(mktemp -d "$work/$name.XXXXXX")
    tar -xzf "$file" -C "$partial" --no-same-owner
    chmod 755 "$partial"
    mv -nT "$partial" "$work/$name"
  fi
}

# stage SOURCE NAME: copies a file or directory into bin/ unless it is there.
stage() {
  [[ -e $bin/$2 ]] || cp -a "$1" "$bin/$2"
  diff -rq "$1" "$bin/$2" >/dev/null || fail "Staged copy differs, move it aside: $bin/$2"
}

check() {
  (cd "$bin" && sha256sum -c <<<"$pins") || fail "Staged executables do not match the pins"
  local name
  for name in t3 codex codex-code-mode-host rg codex-resources/bwrap; do
    [[ -f $bin/$name && ! -L $bin/$name && -x $bin/$name ]] || fail "Not an executable file: $bin/$name"
  done
  for name in lib client node_modules resource-monitor; do
    [[ -d $bin/$name ]] || fail "Missing T3 Code directory: $bin/$name"
  done
}

case ${1:-fetch} in
fetch)
  umask 022
  mkdir -p "$work/dl" "$work/tmp" "$bin/codex-resources"
  chmod 700 "$work"
  export TMPDIR=$work/tmp
  archive "$t3_name" "$t3_url" "$t3_sha"
  archive "$codex_name" "$codex_url" "$codex_sha"
  for name in t3 lib client node_modules resource-monitor; do
    stage "$work/$t3_name/t3-linux-x64/$name" "$name"
  done
  stage "$work/$codex_name/bin/codex" codex
  stage "$work/$codex_name/bin/codex-code-mode-host" codex-code-mode-host
  stage "$work/$codex_name/codex-path/rg" rg
  stage "$work/$codex_name/codex-resources/bwrap" codex-resources/bwrap
  check
  ;;
check) check ;;
*) fail "Usage: artifacts.sh [fetch|check]" ;;
esac
