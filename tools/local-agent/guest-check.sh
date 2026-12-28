#!/bin/sh
# Executed in the Android guest with private mounts and a dropped UID.
set -eu
umask 077
test "$(id -u)" = 5901
test "$(id -g)" = 5901
grep -Eq '^CapEff:[[:space:]]+0+$' /proc/self/status
grep -Eq '^NoNewPrivs:[[:space:]]+1$' /proc/self/status
test ! -e /system/bin/sh
test ! -e "$HOME/.codex/auth.json"
test ! -e "$HOME/.t3"
mkdir -p "$CODEX_HOME"
echo "identity uid=$(id -u) gid=$(id -g) arch=$(uname -m) kernel=$(uname -r) libc=$(getconf GNU_LIBC_VERSION) capabilities=0 noNewPrivs=1"
status=0
cat >"$CODEX_HOME/config.toml" <<'TOML'
[mcp_servers.phone]
command = "/usr/local/bin/phone-mcp"
enabled_tools = ["phone_status"]
TOML
probe --mcp || status=1
timeout -k 4 35 offline || {
  echo stage=offline-failed
  status=1
}
timeout -k 8 45 t3check || {
  echo stage=t3-failed
  status=1
}
exit "$status"
