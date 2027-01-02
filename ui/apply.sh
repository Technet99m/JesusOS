#!/usr/bin/env bash
# Install the JesusOS look into a synced platform tree, or take it out again.
set -euo pipefail
if (($# != 2)) || [[ $1 != check && $1 != apply && $1 != revert ]]; then
  echo "Usage: ui/apply.sh check|apply|revert PLATFORM_DIRECTORY" >&2
  exit 2
fi
here=$(cd "$(dirname "$0")" && pwd) platform=$(realpath -e -- "$2")
projects=(packages/inputmethods/LatinIME frameworks/base packages/overlays/Lineage packages/apps/ThemePicker
  packages/apps/Launcher3 packages/apps/Settings packages/apps/LineageParts packages/apps/ExactCalculator
  packages/apps/SetupWizard packages/apps/Updater lineage-sdk vendor/lineage)
target=$platform/vendor/jesus
work=$(mktemp -d)
trap 'find "$work" -delete' EXIT
python3 -IB "$here/tools/branding.py" "$platform" "$work/branding"
java "$here/tools/Art.java" "$here/vendor" "$work/recovery"
recovery=$platform/bootable/recovery
images=(res-{mdpi,hdpi,xhdpi,xxhdpi,xxxhdpi}/images/{logo_image,logo_image_switch,fastbootd}.png)
mkdir "$work/original"
git -C "$recovery" archive HEAD -- "${images[@]}" | tar -xf - -C "$work/original"

apply_patch() {
  local project=$1
  shift
  # SetupWizard's title hunk keeps its leading context but ends before
  # the privacy text, which differs between platform revisions.
  if [[ $project == packages/apps/SetupWizard ]]; then
    set -- --unidiff-zero "$@"
  fi
  git -C "$platform/$project" apply "$@" "$here/patches/${project//\//_}.patch"
}

try() { # DIRECTION PROJECT: would the patch go on (or come off) cleanly?
  local flag=()
  [[ $1 == revert ]] && flag=(--reverse)
  apply_patch "$2" --check "${flag[@]}" 2>/dev/null
}
projects+=(packages/apps/Contacts)
projects+=(packages/apps/DocumentsUI)

files() { # Product files, as "source<TAB>path under vendor/jesus"
  (cd "$here/vendor" && find . -type f -printf 'vendor/%P\t%P\n')
  (cd "$here/design" && find AndroidManifest.xml res src -type f -printf 'design/%p\tdesign/%p\n')
}

projects+=(packages/apps/Dialer)
projects+=(packages/apps/DeskClock)

# Look at every project before touching any, so a conflict never leaves half a theme.
projects+=(packages/apps/Twelve)
failed=0
projects+=(packages/apps/Messaging)
projects+=(packages/modules/IntentResolver)
for project in "${projects[@]}"; do
  if try apply "$project"; then
    state=absent
  elif try revert "$project"; then
    state=applied
  else state=conflict; fi
  printf '%-28s %s\n' "$project" "$state"
  case $1:$state in
    *:conflict | apply:applied | revert:absent) failed=1 ;;
  esac
done

# The recovery art is outside vendor/jesus. Only replace exact upstream files,
# and only restore over our own output. Check every density before any edit.
expected=original
if [[ -e $target || -L $target ]]; then
  expected=recovery
  if [[ -L $target || -L $target/branding ]] || ! diff -qr --no-dereference "$work/branding" "$target/branding"; then
    echo "Staged branding differs from the generated resources." >&2
    failed=1
  fi
elif [[ $1 == revert ]] || try revert vendor/lineage; then
  echo "Missing $target" >&2
  failed=1
fi
for file in "${images[@]}"; do
  if [[ $(realpath -e "$recovery/$file") != "$recovery/$file" ]] ||
    ! cmp -s "$work/$expected/$file" "$recovery/$file"; then
    echo "Unexpected recovery artwork at $file" >&2
    failed=1
  fi
done
[[ $1 == check ]] && exit "$failed"
((failed == 0)) || {
  echo "Nothing was changed." >&2
  exit 1
}

if [[ $1 == apply ]]; then
  [[ ! -e $target ]] || {
    echo "$target already exists. Nothing was changed." >&2
    exit 1
  }
  for project in "${projects[@]}"; do
    apply_patch "$project"
  done
  while IFS=$'\t' read -r from to; do
    install -D -m 644 "$here/$from" "$target/$to"
  done < <(files)
  cp -R "$work/branding" "$target/"
  art=recovery
else
  for project in "${projects[@]}"; do
    apply_patch "$project" --reverse
  done
  while IFS=$'\t' read -r _ to; do
    [[ ! -e $target/$to ]] || rm -- "$target/$to"
  done < <(files)
  while IFS= read -r -d '' file; do
    rm -- "$target/branding/${file#"$work/branding/"}"
  done < <(find "$work/branding" -type f -print0)
  [[ ! -d $target ]] || find "$target" -depth -type d -empty -delete
  art=original
fi
for file in "${images[@]}"; do
  install -m 644 "$work/$art/$file" "$recovery/$file"
done
echo "Done."
