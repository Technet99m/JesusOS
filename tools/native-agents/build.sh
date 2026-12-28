#!/usr/bin/env bash
# Export the pinned upstream tree. Never prebuild in a developer checkout.
set -euo pipefail
umask 077
pin=c89cf6ea576b86f1bbea7381b76d9f38791cedc4
here=$(cd "$(dirname "$0")" && pwd -P)
fail() {
  echo "$*" >&2
  exit 1
}
[[ $# == 3 && $3 =~ ^(x86_64|arm64-v8a)$ ]] ||
  fail "Usage: build.sh T3_GIT_CHECKOUT NEW_PRIVATE_DIRECTORY x86_64|arm64-v8a"
repo=$(realpath -e "$1")
out=$(realpath -m "$2")
abi=$3
[[ $out != "$repo"/* && $out != "$(realpath "$here/../..")"/* ]] || fail "Build outside the source trees"
[[ ! -e $out && ! -L $out ]] || fail "Use a new output directory"
git -C "$repo" cat-file -e "$pin^{commit}" || fail "Fetch android-beta-866 in the T3 checkout"
mkdir -m 700 "$out"
cd "$out"
if git rev-parse --is-inside-work-tree >/dev/null 2>&1; then fail "Build outside Git"; fi
mkdir src
git -C "$repo" archive "$pin" | tar -x -C src

# Never inherit public Expo substitutions, upstream relay settings or cloud credentials.
for name in "${!EXPO_@}" "${!T3CODE_@}" "${!SENTRY_@}"; do unset "$name"; done
unset GH_TOKEN GITHUB_TOKEN
export APP_VARIANT=preview CI=1 EXPO_NO_TELEMETRY=1 EXPO_NO_GIT_STATUS=1 EXPO_NO_DOTENV=1
export T3CODE_MOBILE_UPDATES_ENABLED=0 SENTRY_DISABLE_AUTO_UPLOAD=true DO_NOT_TRACK=1
export TMPDIR="$out/tmp"
mkdir "$TMPDIR"
cd src
git apply --whitespace=error "$here/mobile.patch"
offline=()
if [[ ${JESUSOS_OFFLINE:-} == 1 ]]; then offline=(--offline); fi
pnpm --filter '@t3tools/mobile...' install --frozen-lockfile --ignore-scripts "${offline[@]}"
(cd apps/mobile && pnpm exec expo prebuild --platform android --no-install)
git apply --whitespace=error "$here/android.patch"
main=apps/mobile/android/app/src/main
cp "$here/JesusPhone.kt" "$main/java/com/t3tools/t3code/preview/"
if [[ -n ${JESUSOS_TRUST:-} ]]; then
  mkdir "$out/trust"
  cp "$here/../../apps/JesusAssistant/AndroidManifest.xml" "$out/trust/"
  python3 -IB "$here/../platform/trust.py" "$JESUSOS_TRUST" "$out/trust"
  mkdir -p "$main/res/raw"
  cp "$out/trust/res/raw/jesusos_trust.pem" "$main/res/raw/"
  cp "$out/trust/res/xml/jesusos_trust.xml" "$main/res/xml/network_security_config.xml"
fi
cd apps/mobile/android
export NODE_ENV=production NODE_OPTIONS=--max-old-space-size=4096
./gradlew "${offline[@]}" --no-daemon --max-workers=4 --console=plain :app:assembleRelease \
  -x lintVitalAnalyzeRelease -x lintVitalRelease -x lintVitalReportRelease \
  -PreactNativeArchitectures="$abi"
cp app/build/outputs/apk/release/app-release.apk "$out/JesusMobile.apk"
cd "$out"
printf '%s %s\n' "$pin" "$abi" >upstream
sha256sum JesusMobile.apk >SHA256SUMS
cat SHA256SUMS
