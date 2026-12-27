# Open the assistant with long-press Power

This static resource overlay changes three defaults in the `lineage_sdk_phone_x86_64` userdebug image. It contains no code and has not been built or booted yet.

| Input | LineageOS default | With this overlay |
| --- | --- | --- |
| Default assistant | None | `org.jesusos.assistant` |
| Hold Power for 500 ms | Power menu | Assistant |
| Power + Volume Up | Mute shortcut, if enabled | Power menu |
| Meta+Space | Assistant | Assistant, no change needed |

## Add it to the image

1. Copy `Android.bp`, `AndroidManifest.xml`, `product.mk` and `res/values/config.xml` to `vendor/extra/shortcut/`.
2. Add this line to `vendor/extra/product.mk`, which already installs `JesusAssistant`:

   ```make
   $(call inherit-product, vendor/extra/shortcut/product.mk)
   ```

**Do both through `stage-product.sh`.** It generates `vendor/extra` and rejects local edits, so a manual copy makes its next `apply`, `verify` or `revert` fail. After the `find` loop that copies `src` and `res`, add:

```bash
shortcut=$manifest/tools/platform/shortcut
for path in Android.bp AndroidManifest.xml product.mk res/values/config.xml; do
  [[ -f $shortcut/$path && $(realpath -e -- "$shortcut/$path") == "$shortcut/$path" &&
    $(stat -c %h -- "$shortcut/$path") == 1 ]] || fail "Expected a regular shortcut input"
  mkdir -p -- "$(dirname "$stage/shortcut/$path")"
  install -m 600 -- "$shortcut/$path" "$stage/shortcut/$path"
done
echo '$(call inherit-product, vendor/extra/shortcut/product.mk)' >>"$stage/product.mk"
```

Update `stage-product.test.ts` to match.

## Assistant manifest

**Recommended:** set `android:enabled="true"` on `.JesusVoiceService` in `apps/JesusAssistant/AndroidManifest.xml` and update the comment above it. Android then selects the service at first boot.

The shortcut also works without this change. The service is currently disabled, so Android selects `.AssistActivity`. But Android only picks the voice service when the role changes hands or at boot. If the app already holds the role when the user turns on agent mode, screen questions stay unavailable until a reboot or until the user selects another assistant and switches back.

Enabling the service does not turn on agent mode or screen access. Until the user allows both, the service opens `AssistActivity`. After the change, `power.ts` and `assist-role.ts` in `tools/emulator/` must expect `.JesusVoiceService` in the `assistant` setting. The focused window is still `AssistActivity`.

## Screen data and permissions

The overlay grants nothing itself, but holding the assistant role has effects:

- **Screen access stays off.** The `READ_SCREEN_CONTEXT` app op defaults to ignored in this release, and granting the role does not change it. The user must still allow it.
- **Role permissions are not granted.** The role covers SMS and call log permissions, but only those an app requests. JesusAssistant requests none. Check this again before adding any `uses-permission` entry.
- **Two app ops are allowed by the role**, on any phone where the app is the assistant: `receive_sensitive_notifications` and, if its feature flag is on, `read_restricted_messages`. They don't provide notification or SMS access without the separate permissions.

## Power menu and emergency access

- Power + Volume Up opens the power menu, including on the lock screen. This replaces the mute shortcut in **Prevent ringing**.
- Pressing Power five times still starts Emergency SOS if it is enabled. The overlay does not touch that gesture or the lock screen's Emergency button.
- Until setup finishes, or if there is no assistant, holding Power opens the power menu.
- On the lock screen, holding Power launches the assistant, which closes itself until the phone is unlocked. Use Power + Volume Up there.
- The user can switch back in Settings, under the power button gesture. A saved choice overrides these defaults.

## Meta+Space

Android already assigns Meta+Space to the assistant, so there is no conflict and nothing to add. Ctrl+Space switches the keyboard layout. The shortcut works only when the phone is unlocked and set up. A focused window that captures system shortcuts receives it first. The computer running the emulator may also intercept Super+Space or Cmd+Space.

## Verify

Start with wiped user data so that saved settings can't hide a wrong default. Check the installed file at `product/overlay/JesusShortcutOverlay.apk`, finish setup, unlock, and run these before any test changes the role or settings:

```bash
adb shell cmd overlay lookup android android:string/config_defaultAssistant          # org.jesusos.assistant
adb shell cmd overlay lookup android android:integer/config_longPressOnPowerBehavior # 5
adb shell cmd overlay lookup android android:integer/config_keyChordPowerVolumeUp    # 2
adb shell settings get global power_button_long_press      # null
adb shell settings get global key_chord_power_volume_up    # null
adb shell cmd role get-role-holders --user 0 android.app.role.ASSISTANT # org.jesusos.assistant
adb shell settings --user 0 get secure assistant           # .JesusVoiceService, or .AssistActivity without the manifest change
adb shell settings --user 0 get secure assist_structure_enabled  # 0
adb shell settings --user 0 get secure assist_screenshot_enabled # 0
adb shell appops get org.jesusos.assistant READ_SCREEN_CONTEXT   # not "allow"
adb shell "dumpsys window policy | grep mLongPressOnPowerBehavior" # LONG_PRESS_POWER_ASSISTANT
adb shell "dumpsys input | grep mPowerVolUpBehavior"               # 2
```

Then try each input from Home, Settings and Jelly:

```bash
adb shell input keyevent --duration 1000 KEYCODE_POWER                      # assistant
adb shell input keyboard keycombination KEYCODE_META_LEFT KEYCODE_SPACE     # assistant
adb shell input keycombination -t 1000 KEYCODE_POWER KEYCODE_VOLUME_UP      # power menu
```

Repeat the power menu check on the lock screen. Reboot and confirm that the role and all three inputs still work. Do not trigger Emergency SOS as a test, because it can place a call.

## Known blocker for the existing tests

The image build does not depend on this, but `assist-role.ts`, `ask-screen.ts` and `visual-t3.ts` in `tools/emulator/` stop if an assistant is already selected. With this overlay one always is.

Changing only that first check is not enough. The role falls back to its default holder, so `cmd role remove-role-holder` immediately selects JesusAssistant again and a cleanup that waits for an empty role times out. On this image, those tests should expect `org.jesusos.assistant` before and after the run. `ask-screen.ts` and `visual-t3.ts` also wait for the voice service after assigning the role, so they need the manifest change above.
