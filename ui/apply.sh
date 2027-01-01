#!/usr/bin/env bash
# Install the JesusOS look into a synced platform tree, or take it out again.
set -euo pipefail
if (($# != 2)) || [[ $1 != check && $1 != apply && $1 != revert ]]; then
  echo "Usage: ui/apply.sh check|apply|revert PLATFORM_DIRECTORY" >&2
  exit 2
fi
here=$(cd "$(dirname "$0")" && pwd) platform=$(realpath -e -- "$2")
projects=(frameworks/base packages/overlays/Lineage packages/apps/ThemePicker
  packages/apps/Launcher3 packages/apps/Settings packages/apps/LineageParts packages/apps/ExactCalculator
  lineage-sdk vendor/lineage)
target=$platform/vendor/jesus

try() { # DIRECTION PROJECT: would the patch go on (or come off) cleanly?
  local flag=()
  [[ $1 == revert ]] && flag=(--reverse)
  git -C "$platform/$2" apply --check "${flag[@]}" "$here/patches/${2//\//_}.patch" 2>/dev/null
}
projects+=(packages/apps/Contacts)

files() { # Product files, as "source<TAB>path under vendor/jesus"
  (cd "$here/vendor" && find . -type f -printf 'vendor/%P\t%P\n')
  (cd "$here/design" && find AndroidManifest.xml res src -type f -printf 'design/%p\tdesign/%p\n')
}

projects+=(packages/apps/DeskClock)

# Look at every project before touching any, so a conflict never leaves half a theme.
failed=0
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
    git -C "$platform/$project" apply "$here/patches/${project//\//_}.patch"
  done
  while IFS=$'\t' read -r from to; do
    install -D -m 644 "$here/$from" "$target/$to"
  done < <(files)
else
  for project in "${projects[@]}"; do
    git -C "$platform/$project" apply --reverse "$here/patches/${project//\//_}.patch"
  done
  while IFS=$'\t' read -r _ to; do
    [[ ! -e $target/$to ]] || rm -- "$target/$to"
  done < <(files)
  [[ ! -d $target ]] || find "$target" -depth -type d -empty -delete
fi
echo "Done."
