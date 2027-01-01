#!/usr/bin/env bash
# Runs the card tests against a real T3 server and provider.ts, without a network. See README.md.
set -euo pipefail
umask 077
die() {
  echo "card fixture: $1" >&2
  exit 2
}

build_limit=180
case ${1-} in
card) tests=(TestCardRealServer TestCardAskRealServer) limit=200 slow=0 ;;
ask) tests=(TestCardAskRealServer) limit=140 slow=0 ;;
peer) tests=(TestPeerCardRealServer) limit=140 slow=0 ;;
all) tests=(TestCardRealServer TestCardAskRealServer TestPeerCardRealServer TestQuickRealServer) limit=340 slow=0 ;;
draft) tests=(TestPeerCardRealServer) limit=260 slow=0 ;;
slow-peer) tests=(TestPeerCardRealServer) limit=440 slow=0 ;;
slow) tests=(TestCardRealServer) limit=440 slow=1 ;; # One reply takes over 5 minutes.
*) die "usage: run.sh card|ask|peer|all|slow|slow-peer|draft" ;;
esac

if [[ ${2-} != --inside ]]; then
  [[ $# == 1 ]] || die "usage: run.sh card|ask|peer|all|slow|slow-peer|draft"
  here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd -P)
  # Messages name the variable, never its value.
  for name in JESUSD_T3 BUN GO; do
    value=${!name-}
    case $name in
    BUN) value=${value:-$(command -v bun || true)} ;;
    GO) value=${value:-$(command -v go || true)} ;;
    esac
    [[ $value == /* && -f $value && -x $value ]] || die "$name must be the absolute path of an executable"
    printf -v "$name" %s "$value"
  done
  root=${FIXTURE_ROOT-}
  [[ $root == /* ]] || die "FIXTURE_ROOT must be an absolute path"
  repo=$(realpath -e -- "$here/../../../..")
  [[ $(realpath -m -- "$root")/ != "$repo"/* ]] || die "FIXTURE_ROOT must be outside the checkout"
  [[ -e $root || -L $root ]] || mkdir -m 700 -- "$root" 2>/dev/null || die "cannot create FIXTURE_ROOT"
  [[ -d $root && ! -L $root && -O $root && $(stat -c %a -- "$root") == 700 ]] ||
    die "FIXTURE_ROOT must be your own directory with mode 0700"
  root=$(realpath -e -- "$root")
  mkdir -p -- "$root/cache"
  run=$(mktemp -d -- "$root/run.XXXXXX")
  trap 'rmdir -- "$run"' EXIT # Its contents exist only in the sandbox's tmpfs.

  spaces=(--mount --net --pid --fork --mount-proc --kill-child)
  ((EUID == 0)) || spaces+=(--map-root-user)
  # Nothing is inherited from the caller's environment.
  timeout --foreground -k 5 $((build_limit + limit + 20)) env -i \
    PATH=/usr/sbin:/usr/bin:/sbin:/bin LANG=C.UTF-8 HOME="$run" TMPDIR="$run" \
    GOCACHE="$root/cache" GOPATH="$run/gopath" GOENV=off GOPROXY=off GOTOOLCHAIN=local \
    GOTELEMETRY=off GOFLAGS=-buildvcs=false CGO_ENABLED=0 \
    JESUSD_T3="$JESUSD_T3" JESUSD_PEER_GUARD="${JESUSD_PEER_GUARD:-}" BUN="$BUN" GO="$GO" FIXTURE_DIR="$here" \
    unshare "${spaces[@]}" "$BASH" "$here/run.sh" "$1" --inside
  exit
fi

# Inside the sandbox. Refuse to go on if any part of it is missing.
[[ $$ == 1 ]] || die "not in a private PID namespace"
[[ $(ip -o link | wc -l) == 1 && $(ip -o link) == *LOOPBACK* ]] || die "not in a private network namespace"
{
  # The host's files become read-only. Only the scratch tmpfs and the Go cache can be written.
  mount -o remount,bind,ro=recursive /
  mount --bind "$GOCACHE" "$GOCACHE"
  mount -o remount,bind,rw "$GOCACHE"
  mount -t tmpfs -o size=1500m,mode=700,nosuid,nodev tmpfs "$TMPDIR"
  ip link set lo up
} 2>/dev/null || die "cannot set up the sandbox"

mode=()
if [[ $1 == draft ]]; then
  export JESUSD_DRAFT_PEER=1
  mode=(--draft)
fi
printf '#!/bin/bash\nexec %q --no-install %q %s "$@"\n' "$BUN" "$FIXTURE_DIR/provider.ts" "${mode[*]}" >"$TMPDIR/provider"
chmod 700 "$TMPDIR/provider"
if [[ $1 == slow-peer ]]; then export JESUSD_SLOW_PEER=1; fi
export JESUSD_BRIDGE=$TMPDIR/t3bridge JESUSD_REPLY_FIXTURE=$TMPDIR/provider JESUSD_SLOW=$slow

cd "$FIXTURE_DIR/../../jesusd"
timeout -k 5 "$build_limit" "$GO" build -trimpath -o "$JESUSD_BRIDGE" jesusos.org/t3bridge || die "t3bridge did not build"
timeout -k 5 "$build_limit" "$GO" test -c -trimpath -o "$TMPDIR/jesusd.test" . || die "tests did not build"

pattern=$(
  IFS='|'
  echo "${tests[*]}"
)
"$TMPDIR/jesusd.test" -test.run "^($pattern)\$" -test.v -test.timeout "${limit}s" | tee "$TMPDIR/log"
for test in "${tests[@]}"; do # A skipped or renamed test also exits 0.
  grep -q "^--- PASS: $test " "$TMPDIR/log" || die "$test did not run"
done
