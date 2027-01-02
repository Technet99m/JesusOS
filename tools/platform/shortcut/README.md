# Open the assistant with long-press Power

This static resource overlay changes three defaults in the `lineage_sdk_phone_x86_64` userdebug image. The first boot test checks the assistant role, voice service and effective Power behavior.

| Input                 | Upstream default          | With this overlay       |
| --------------------- | ------------------------- | ----------------------- |
| Default assistant     | None                      | `org.jesusos.assistant` |
| Hold Power for 500 ms | Power menu                | Assistant               |
| Power + Volume Up     | Mute shortcut, if enabled | Power menu              |
| Meta+Space            | Assistant                 | Assistant               |

## Installation

The product staging script copies these resources into the phone userdebug product. JesusVoiceService is enabled in the manifest. On an unlocked phone, hold Power or press Meta+Space to open the [assistant prompt](../../emulator/README.md#check-the-reply-prompt) over the current app. You can type a question without enabling screen capture. Open **T3 Code** from Home for the full T3 conversation.

## Screen data and permissions

The overlay grants nothing itself, but holding the assistant role has effects:

- **Screen access stays off.** The `READ_SCREEN_CONTEXT` app op defaults to ignored in this release, and granting the role does not change it. The user must still allow it.
- **Role permissions are not granted.** The role covers SMS and call log permissions, but only those an app requests. JesusAssistant requests no SMS or call log permissions. Check this again before adding any `uses-permission` entry.
- **Two app ops are allowed by the role**, on any phone where the app is the assistant: `receive_sensitive_notifications` and, if its feature flag is on, `read_restricted_messages`. They don't provide notification or SMS access without the separate permissions.

## Power menu and emergency access

- Power + Volume Up opens the power menu, including on the lock screen. This replaces the mute shortcut in **Prevent ringing**.
- Pressing Power five times still starts Emergency SOS if it is enabled. The overlay does not touch that gesture or the lock screen's Emergency button.
- Until setup finishes, or if there is no assistant, holding Power opens the power menu.
- On the lock screen, holding Power launches the assistant, which closes itself until the phone is unlocked. Use Power + Volume Up there.
- The user can switch back in Settings, under the power button gesture. A saved choice overrides these defaults.

## Meta+Space

Android already assigns Meta+Space to the assistant. The separate [keyboard focus patch](../../../ui/ask/README.md#keyboard-focus) protects early typing while the prompt opens. Ctrl+Space switches the keyboard layout. The shortcut works only when the phone is unlocked and set up. A focused window that captures system shortcuts receives it first. The computer running the emulator may also intercept Super+Space or Cmd+Space.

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

With screen access off, verify that each assistant shortcut opens an empty prompt without a screenshot. On screens that hide overlays, expect a text-only dialog. Dismiss the prompt before testing the next shortcut.

Repeat the power menu check on the lock screen. Reboot and confirm that the role and all three inputs still work. Do not trigger Emergency SOS as a test, because it can place a call.
