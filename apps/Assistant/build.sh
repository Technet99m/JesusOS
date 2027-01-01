#!/usr/bin/env bash
# Compile one SDK-only fixture without touching the Android source tree or a device.
set -euo pipefail
umask 077

if (($# < 1 || $# > 2)); then
    echo "Usage: $0 PRIVATE_OUTPUT_DIRECTORY [FIXTURE_DIRECTORY]" >&2
    exit 2
fi
here=$(cd "$(dirname "$0")" && pwd -P)
root=$(cd "$here/../.." && pwd -P)
app=$(cd "${2:-$here}" && pwd -P)
out=$(realpath -m "$1")
case "$out/" in
    "$root/"*)
        echo "Choose a private output directory outside the checkout" >&2
        exit 2
        ;;
esac
sdk=${ANDROID_HOME:?Set ANDROID_HOME to an Android SDK with platform 35 and build-tools 35.0.0}
tools="$sdk/build-tools/35.0.0"
platform="$sdk/platforms/android-35/android.jar"
if [[ "$app" == "$root/apps/JesusAssistant" ]]; then
    # The built-in assistant declares Android 17 screen context capabilities.
    platform=${JESUSOS_ANDROID_JAR:-"$sdk/platforms/android-37/android.jar"}
    if [[ ! -f "$platform" ]]; then
        echo "Install platform 37 or set JESUSOS_ANDROID_JAR to the Android 17 public android.jar" >&2
        exit 1
    fi
fi
# The built-in assistant is two modules in one app.
modules=("$app")
if [[ "$app" == "$root/apps/JesusAssistant" ]]; then
    modules+=("$root/apps/QuickChat")
fi
mkdir -p "$out"
work=$(mktemp -d "$out/$(basename "$app").XXXXXXXX")
echo "Intermediate files: $work" >&2
export TMPDIR="$work"
mkdir "$work/gen" "$work/classes"

resources=()
sources=("$work/gen")
for module in "${modules[@]}"; do
    sources+=("$module/src")
    [[ -d "$module/res" ]] || continue
    zip="$work/resources-$(basename "$module").zip"
    "$tools/aapt2" compile --dir "$module/res" -o "$zip"
    resources+=("$zip")
done
assets=()
if [[ -d "$app/assets" ]]; then
    assets=(-A "$app/assets")
fi
"$tools/aapt2" link -I "$platform" --manifest "$app/AndroidManifest.xml" \
    --java "$work/gen" "${assets[@]}" -o "$work/base.apk" "${resources[@]}"
mapfile -d '' files < <(find "${sources[@]}" -name '*.java' -print0)
jars=()
if [[ -d "$app/libs" ]]; then
    jars=("$app"/libs/*.jar)
fi
javac --release 11 -encoding UTF-8 -classpath "$platform:$app/libs/*" -d "$work/classes" "${files[@]}"
jar --create --file "$work/classes.jar" -C "$work/classes" .
"$tools/d8" --lib "$platform" --min-api 29 --output "$work" "$work/classes.jar" "${jars[@]}"
jar --update --file "$work/base.apk" -C "$work" classes.dex
if [[ -d "$app/lib" ]]; then
    # Allow Android to load uncompressed JNI libraries directly from a read-only APK.
    jar --update --no-compress --file "$work/base.apk" -C "$app" lib
fi
"$tools/zipalign" -P 16 4 "$work/base.apk" "$work/aligned.apk"

# Reuse the local key so an in-place fixture update keeps its private test data.
key="$out/fixture.p12"
pass="$out/fixture.pass"
exec 9>"$out/fixture.lock"
flock 9
if [[ ! -e "$key" ]]; then
    openssl rand -hex 32 >"$pass"
    keytool -genkeypair -keystore "$key" -storetype PKCS12 -alias fixture \
        -storepass:file "$pass" -keyalg RSA -keysize 2048 \
        -dname "CN=Emulator fixture" -validity 365
fi
flock -u 9
"$tools/apksigner" sign --ks "$key" --ks-pass "file:$pass" --v4-signing-enabled false \
    --out "$work/signed.apk" "$work/aligned.apk"
"$tools/apksigner" verify "$work/signed.apk"
apk="$out/$(basename "$app").apk"
mv "$work/signed.apk" "$apk"
echo "$apk"
