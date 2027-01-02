#!/usr/bin/env bash
# Palette, widget and gesture checks. Platform tests also need Python 3 and Git.
set -euo pipefail
ui=$(cd "$(dirname "$0")/.." && pwd) work=$(mktemp -d)
trap 'find "$work" -delete' EXIT

# The launcher's side of the widgets, as it is really applied
git -C "$work" apply --include='*/widget/LiveWidgets.java' "$ui/patches/packages_apps_Launcher3.patch"
# The keyboard's memory of the language used in each chat
git -C "$work" apply --include='*/latin/ChatLanguages.java' "$ui/patches/packages_inputmethods_LatinIME.patch"
# Likewise the sizes in Files
git -C "$work" apply --include='*/places/Usage.java' "$ui/patches/packages_apps_DocumentsUI.patch"

mkdir "$work/platform" "$work/classes"
# Take the palette and gesture policy out of the patch, so the test covers what is really applied.
git init -q "$work/base"
git -C "$work/base" apply --include='*/theme/NamedPalette.java' --include='*/shade/QuickPulldown.java' --include='*/shade/ShadeLayout.java' --include='*/viewmodel/LockscreenGroup.java' "$ui/patches/frameworks_base.patch"
git -C "$work/base" apply --include='*/homepage/Accent.java' "$ui/patches/packages_apps_Settings.patch"
find "$work/base/packages" "$work/base/src" "$ui/tests" -name '*.java' -print0 |
  xargs -0 javac -encoding UTF-8 -d "$work/classes" \
    "$ui"/vendor/fetch/src/org/jesusos/fetch/{ProcStat,History,Units,Sampler,Live}.java \
    "$ui"/design/src/org/jesusos/design/{Squares,Cassette}.java \
    "$work/src/com/android/launcher3/widget/LiveWidgets.java" \
    "$work/java/src/com/android/inputmethod/latin/ChatLanguages.java" \
    "$work/src/com/android/documentsui/places/Usage.java"
java -cp "$work/classes" com.android.systemui.theme.PaletteCheck
java -cp "$work/classes" org.jesusos.design.SquaresTest
java -cp "$work/classes" org.jesusos.design.CassetteTest
java -cp "$work/classes" com.android.documentsui.places.UsageTest
java -cp "$work/classes" org.jesusos.fetch.ReadingsTest
java -cp "$work/classes" org.jesusos.fetch.LiveTest
java -cp "$work/classes" com.android.systemui.shade.QuickPulldownCheck
java -cp "$work/classes" com.android.inputmethod.latin.ChatLanguagesTest
java -cp "$work/classes" com.android.systemui.qs.panels.shade.ShadeLayoutTest
java -cp "$work/classes" com.android.systemui.keyguard.ui.viewmodel.LockscreenGroupTest

# With a platform tree, also apply and revert against copies of the files the patches touch.
if (($#)); then
  for patch in "$ui"/patches/*.patch; do
    case $(basename "$patch" .patch) in
      packages_inputmethods_LatinIME) project=packages/inputmethods/LatinIME ;;
      frameworks_base) project=frameworks/base ;;
      packages_apps_Dialer) project=packages/apps/Dialer ;;
      packages_modules_IntentResolver) project=packages/modules/IntentResolver ;;
      packages_overlays_Lineage) project=packages/overlays/Lineage ;;
      packages_apps_ThemePicker) project=packages/apps/ThemePicker ;;
      packages_apps_Contacts) project=packages/apps/Contacts ;;
      packages_apps_DocumentsUI) project=packages/apps/DocumentsUI ;;
      packages_apps_Launcher3) project=packages/apps/Launcher3 ;;
      packages_apps_Messaging) project=packages/apps/Messaging ;;
      packages_apps_Settings) project=packages/apps/Settings ;;
      packages_apps_Twelve) project=packages/apps/Twelve ;;
      packages_apps_LineageParts) project=packages/apps/LineageParts ;;
      packages_apps_DeskClock) project=packages/apps/DeskClock ;;
      packages_apps_ExactCalculator) project=packages/apps/ExactCalculator ;;
      packages_apps_Updater) project=packages/apps/Updater ;;
      packages_apps_SetupWizard) project=packages/apps/SetupWizard ;;
      lineage-sdk) project=lineage-sdk ;;
      vendor_lineage) project=vendor/lineage ;;
      *)
        echo "Unknown project patch: $patch" >&2
        exit 1
        ;;
    esac
    git init -q "$work/platform/$project"
    while read -r _ _ path; do
      git -C "$1/$project" cat-file -e "HEAD:$path" 2>/dev/null || continue
      mkdir -p "$(dirname "$work/platform/$project/$path")"
      git -C "$1/$project" show "HEAD:$path" >"$work/platform/$project/$path"
    done < <(git -C "$work/base" apply --numstat "$patch")
  done
  # Include all translations from HEAD, never local feed settings or build outputs.
  platform_root=$1
  resources() {
    local project=$1
    shift
    mkdir -p "$work/platform/$project"
    git -C "$platform_root/$project" archive HEAD -- "$@" | tar -xf - -C "$work/platform/$project"
  }
  resources lineage-sdk lineage/res/res packages/LineageSettingsProvider/res
  resources packages/apps/LineageParts res
  resources packages/apps/SetupWizard app/src/main/res
  resources packages/apps/Updater app/src/main/res
  resources packages/apps/Twelve app/src/main/res
  resources packages/apps/Dialer java/com/android/dialer/helplines/res
  recovery=$work/platform/bootable/recovery
  git clone -q --shared --no-checkout "$1/bootable/recovery" "$recovery"
  git -C "$recovery" restore --source=HEAD --worktree -- 'res-*/images/*.png'
  sum() { (cd "$work/platform" && find . -type f -not -path '*/.git/*' | sort | xargs sha256sum); }
  before=$(sum)
  "$ui/apply.sh" apply "$work/platform" >/dev/null
  python3 -IB "$ui/tests/branding.py" "$work/platform"
  python3 -IB "$ui/tests/dialer_icons.py" "$work/platform/packages/apps/Dialer" "$work/dialer-icons"
  java -cp "$work/classes" com.android.settings.vpn2.WireGuardScreenCheck "$work/platform"
  java -cp "$work/classes" com.android.settings.homepage.HomeScreenCheck "$work/platform"
  if "$ui/apply.sh" apply "$work/platform" >/dev/null 2>&1; then
    echo "applied twice" >&2
    exit 1
  fi
  "$ui/apply.sh" check "$work/platform"
  java -cp "$work/classes" com.android.inputmethod.KeyboardResourcesCheck "$work/platform"
  java -cp "$work/classes" com.android.systemui.shade.QuickSettingsResourcesCheck "$work/platform"
  java -cp "$work/classes" org.lineageos.twelve.PlayerResourcesCheck "$work/platform"
  for file in "$recovery/res-xxxhdpi/images/fastbootd.png" \
    "$work/platform/vendor/jesus/branding/lineage-sdk/lineage/res/res/values-uk/strings.xml"; do
    cp "$file" "$work/original"
    echo "local edit" >>"$file"
    edited=$(sum)
    if "$ui/apply.sh" revert "$work/platform" >/dev/null 2>&1 || [[ $(sum) != "$edited" ]]; then
      echo "Revert failed to protect local changes to $file" >&2
      exit 1
    fi
    mv "$work/original" "$file"
  done
  "$ui/apply.sh" revert "$work/platform" >/dev/null
  [[ $(sum) == "$before" && ! -e $work/platform/vendor/jesus ]] || {
    echo "revert left changes" >&2
    exit 1
  }
  echo "apply and revert round-trip"
fi
