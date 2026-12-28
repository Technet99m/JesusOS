#!/usr/bin/env bash
# Build only for disposable guests. The short-lived test APK contains test keys.
set -euo pipefail
umask 077
cd "$(dirname "$0")"
out=$(realpath "${1:?Private Live APK output}")
peers=$(realpath "${2:?Private four-peer run directory}")
[[ -O "$out" && -O "$peers" ]] && (((8#$(stat -c %a "$out") & 077) == 0)) && (((8#$(stat -c %a "$peers") & 077) == 0)) || exit 2
root=$(cd ../../../.. && pwd -P)
[[ "$out/" != "$root/"* && "$peers/" != "$root/"* ]] || exit 2
stage=$(mktemp -d "$out/seed.XXXXXXXX")
cp -R Seed "$stage/"
app="$stage/Seed"
mkdir -p "$app/assets" "$app/src/org/jesusos/wireguard"
cp ../../Manager/src/org/jesusos/wgmanager/AndroidVault.java "$app/src/org/jesusos/wgmanager/"
cp ../../{Manager,policy,profiles,store}/src/org/jesusos/wireguard/*.java "$app/src/org/jesusos/wireguard/"
for id in a b c d; do
    cp "$peers/client-$id.conf" "$app/assets/$id.conf"
done
sed -i 's|^AllowedIPs = .*|AllowedIPs = 0.0.0.0/0, ::/0|; /^Address = /a DNS = 10.73.2.1' "$app/assets/b.conf"
# Another identity requesting the same default should be refused before dispatch.
{
    echo "[Interface]"
    printf "PrivateKey = "
    openssl rand -base64 32
    sed -e "1,2d" -e "/^DNS = /d" "$app/assets/b.conf"
} >"$app/assets/conflict.conf"
../../../../apps/Assistant/build.sh "$out" "$app"
