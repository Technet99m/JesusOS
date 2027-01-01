#!/usr/bin/env bash
# Build one small Java app with the Android SDK alone, for testing on a disposable emulator.
# An extra resource directory with a manifest and src beside it, such as ui/design/res, is built as
# a library: its Java and its own R class come along.
# Product builds use the app's Android.bp and platform signing instead.
set -euo pipefail
umask 077
(($# >= 2)) || {
  echo "Usage: build-app.sh APP_DIRECTORY PRIVATE_OUTPUT_DIRECTORY [EXTRA_RES_DIRECTORY...]" >&2
  exit 2
}
app=$(realpath -e -- "$1") out=$(realpath -m -- "$2")
shift 2
sdk=${ANDROID_HOME:?Set ANDROID_HOME to an SDK with platform 35 and build-tools 35.0.0}
bt=$sdk/build-tools/35.0.0 jar=$sdk/platforms/android-35/android.jar
name=$(basename "$app")
mkdir -p "$out"
work=$(mktemp -d "$out/$name.XXXXXXXX")
mkdir "$work/gen" "$work/classes"
n=0 compiled=() sources=("$app/src" "$work/gen") packages=()
for res in "$app/res" "$@"; do
  "$bt/aapt2" compile --dir "$res" -o "$work/res$n.zip"
  compiled+=(-R "$work/res$n.zip")
  n=$((n + 1))
  library=$(dirname "$res")
  if [[ $library != "$app" && -d $library/src && -f $library/AndroidManifest.xml ]]; then
    sources+=("$library/src")
    packages+=(--extra-packages "$(sed -n 's/.*package="\([^"]*\)".*/\1/p' "$library/AndroidManifest.xml")")
  fi
done
"$bt/aapt2" link -I "$jar" --manifest "$app/AndroidManifest.xml" --min-sdk-version 34 \
  --target-sdk-version 35 --java "$work/gen" --auto-add-overlay "${packages[@]}" -o "$work/base.apk" "${compiled[@]}"
find "${sources[@]}" -name '*.java' -print0 |
  xargs -0 javac -source 17 -target 17 -Xlint:-options -encoding UTF-8 -classpath "$jar" -d "$work/classes"
find "$work/classes" -name '*.class' -print0 |
  xargs -0 "$bt/d8" --min-api 34 --lib "$jar" --output "$work"
(cd "$work" && python3 -c 'import zipfile; zipfile.ZipFile("base.apk", "a").write("classes.dex")')
"$bt/zipalign" -f 4 "$work/base.apk" "$work/aligned.apk"
key=$out/test-only.jks
[[ -f $key ]] || keytool -genkeypair -keystore "$key" -storepass testonly -keypass testonly \
  -alias test -keyalg RSA -validity 3650 -dname "CN=JesusOS test only" 2>/dev/null
"$bt/apksigner" sign --ks "$key" --ks-pass pass:testonly --out "$out/$name.apk" "$work/aligned.apk"
echo "$out/$name.apk"
