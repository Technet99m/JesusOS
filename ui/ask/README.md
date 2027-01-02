# Assistant, Contacts and Settings integration

Apply these patches to the synced phone projects with or without the JesusOS theme.

| Patch                           | Project                   | Base                                       |
| ------------------------------- | ------------------------- | ------------------------------------------ |
| `frameworks_base.patch`         | `frameworks/base`         | `a13cf5bff16adc794aabde96c1855f2851fcbd4f` |
| `assistant_keyboard.patch`      | `frameworks/base`         | `a13cf5bff16adc794aabde96c1855f2851fcbd4f` |
| `assistant_ime.patch`           | `frameworks/base`         | the same, after `assistant_keyboard.patch` |
| `assistant_dispatch.patch`      | `frameworks/base`         | after `assistant_ime.patch`                |
| `quick_chat.patch`              | `frameworks/base`         | `a13cf5bff16adc794aabde96c1855f2851fcbd4f` |
| `packages_apps_Launcher3.patch` | `packages/apps/Launcher3` | `09d6825267129355be19677e3caf513ba3e7b3ef` |
| `frameworks_native.patch`       | `frameworks/native`       | `2366c0f273df2d37a667e96c1c267d3459bf4568` |
| `packages_apps_Aperture.patch`  | `packages/apps/Aperture`  | `767ab91bf6cb1f77928752f24994a6deede6467e` |
| `camera.patch`                  | `packages/apps/Aperture`  | after `packages_apps_Aperture.patch`       |
| `packages_apps_Contacts.patch`  | `packages/apps/Contacts`  | `117939bb307da6953448ee26d08f65a2526862c9` |
| `packages_apps_Settings.patch`  | `packages/apps/Settings`  | `3e01adbaf64049d4a67ee492739eed8257da0565` |

```bash
for p in frameworks/base frameworks/native packages/apps/Aperture packages/apps/Contacts packages/apps/Settings packages/apps/Launcher3; do
  git -C PLATFORM/$p apply --check "$PWD/ui/ask/${p//\//_}.patch" &&
  git -C PLATFORM/$p apply "$PWD/ui/ask/${p//\//_}.patch"
done
for p in assistant_keyboard assistant_ime assistant_dispatch quick_chat; do
  git -C PLATFORM/frameworks/base apply --check "$PWD/ui/ask/$p.patch" &&
  git -C PLATFORM/frameworks/base apply "$PWD/ui/ask/$p.patch"
done
git -C PLATFORM/packages/apps/Aperture apply --check "$PWD/ui/ask/camera.patch" &&
git -C PLATFORM/packages/apps/Aperture apply "$PWD/ui/ask/camera.patch"
```

Apply the dispatcher and native patches together before rebuilding. They connect
the system server to InputDispatcher. To remove the patches, use `--reverse`
in reverse order, starting with `assistant_dispatch.patch`, `assistant_ime.patch`
and `assistant_keyboard.patch`. Remove `camera.patch` before `packages_apps_Aperture.patch`.
`quick_chat.patch` shares no file with the others. Apply it together with
`packages_apps_Launcher3.patch`, because Launcher3 uses a method and a class it adds to SystemUI.

## Quick-chat

**Corner swipe.** With `org.jesusos.assistant` as the assistant, the swipe from a bottom corner
draws squares from the corner to the finger, then the empty card. Android opened the assistant as
soon as the swipe was long enough. Now it opens when the finger lets go, and a cancelled gesture
opens nothing. The distance, time and angle are Android's own. Launcher3 sends the position with
`ISystemUiProxy.onAssistantDrag`. The trail takes no touches and is left out of screenshots, so it
isn't on the screen that quick-chat attaches. Other assistants keep Android's lights.

**Room for the bottom line.** The assistant draws the line of minimized chats itself. Whoever provides
the navigation bar inset has to make room for it. With `enable_taskbar_on_phones`, as in our builds,
that is Launcher3's taskbar on phones too, and SystemUI has no navigation bar. Without it, SystemUI's
navigation bar does. Both use `ChatLine` from SystemUI's shared library. It asks
`content://org.jesusos.assistant.status` with the method `line`, again after each change of `/line`:

- `height` (int): dp above the navigation area, 0 without a line. Up to 64 is allowed.
- `token` (Binder): when it dies, the room is given back. Without it the height is ignored.
- `corner` (boolean): false when the user turned the corner swipe off. Then nothing follows the finger.

The bar adds that height to the inset it gives to apps, also if that is 0 because the user turned
the navigation hint off. The line itself, the keyboard and the shade keep the normal inset. Only the
assistant on the system image counts.

Apps that hide the navigation bar get no inset, so the line lies over them. The same goes for a
navigation bar at the side of the screen, as with three buttons in landscape.

`dumpsys window windows` shows who provides the inset: the window with `providedInsets` of type
`navigationBars`. `dumpsys activity service TouchInteractionService` prints `chatLineDp`.

`tests/ChatLineTest.java` checks the sizes with Android's own classes. It needs Java 21 and the class
jar of a finished platform build:

```bash
ask="$PWD/ui/ask"
framework=PLATFORM/out/soong/.intermediates/frameworks/base/framework-minus-apex/android_common/combined/framework.jar
tmp=$(mktemp -d)
git init -q "$tmp"
git -C "$tmp" apply --include='*/ChatLine.java' "$ask/quick_chat.patch"
javac -cp "$framework" -d "$tmp" "$ask/tests/ChatLineTest.java" "$ask/tests/stubs/android/util/Log.java" \
  "$tmp/packages/SystemUI/shared/src/com/android/systemui/shared/system/ChatLine.java"
java -cp "$tmp:$framework" com.android.systemui.shared.system.ChatLineTest
```

## Keyboard focus

After Meta+Space, Android may still have the previous editor focused while it collects
screen context. For the unlocked owner on the default display, with the built-in assistant
selected and overlay access allowed, the patch gives that keyboard's first typing event up
to 500 ms to reach the prompt. When no window has focus during the transition, the total
budget extends to one second to let a cold prompt draw. InputDispatcher keeps the
original pending event and retries at 10 ms intervals or less. Waiting on a key
can delay touch and other input too.

Only an overlay titled `Agents reply` from the installed assistant UID qualifies. Keep this
title in sync with `LiveReply`. If focus is slow, early characters can be lost. The policy
then rejects Enter for the rest of the 5.5 s guard to avoid submitting a partial question.
If the prompt never takes focus, typing during this interval is discarded. The guard ends
on normal handoff or expiry. Always check the prompt and text before sending.

This covers typing from the shortcut keyboard. It does not cover another hardware
keyboard, a long Power press, focus changes after dispatch policy returns or an assistant
that takes longer than the guard. Ctrl+Space and Alt+Tab keep their normal behavior.

### On-screen keyboard

The on-screen keyboard writes straight to the editor it is connected to, so no key event
passes the guard above. `assistant_ime.patch` drops touches on it instead, from any call to
the built-in assistant (Meta+Space, Assist, long Power, or a gesture that only opens the
session) until the keyboard reports that it types into another window. Usually that is the
prompt. The drop input mode of the keyboard's container does this, so InputDispatcher
discards each whole gesture that starts there. Nothing is replayed or passed to the app
below. The status bar, navigation gestures and the app itself keep working. A touch that
began before the call finishes normally, and an unfinished word stays in its editor.

If no prompt appears, the keyboard works again 1.5 s after the assistant's session ends, and
at the latest after the same 5.5 s. A letter tapped too early is lost, so check the prompt
before sending. The window change takes a frame to reach InputDispatcher.
For the first 100 ms, the dispatcher also drops new touches on the default display's
input method window. That extra guard ends early when the assistant takes focus.
It starts at the platform's invocation callback, so touches before that callback
still belong to the editor. Text that a keyboard commits without a new touch,
such as dictation or a held key, is not covered, nor are keys pressed through an
accessibility service.

### Tests

Run the timing tests from the manifest checkout with a JDK and a private temporary directory.

```bash
ask="$PWD/ui/ask"
tmp=$(mktemp -d)
(cd "$tmp" && git apply --include='*/AssistantKeyHandoff.java' "$ask/assistant_keyboard.patch" &&
  git apply --include='*/AssistantImeGuard.java' "$ask/assistant_ime.patch")
javac --release 11 -Xlint:all -Werror -d "$tmp" \
  $(find "$tmp" -name '*.java') "$ask"/tests/Assistant*Test.java
java -cp "$tmp" com.android.server.input.AssistantKeyHandoffTest
java -cp "$tmp" com.android.server.wm.AssistantImeGuardTest
```

To test hit testing and automatic expiry in a configured Linux phone checkout, run

```bash
binary=out/host/linux-x86/nativetest64/inputflinger_tests/inputflinger_tests
m "$binary"
"$binary" --gtest_filter=InputDispatcherTest.AssistantImeHandoffDoesNotRetargetKeyboardTaps
```

On a disposable guest, seed an unsent Draft Box message. Use Meta+Space and type
unique synthetic text immediately, then repeat after the prompt appears. Do this
with both a cold and a warm assistant. Never tap the prompt to force focus or press
Enter. Check the prompt contains the text exactly once, the saved message is unchanged,
and no thread opened or received a message. Stop on the first mismatch.

Repeat with taps on the on-screen keyboard's keys (`input tap`, not `input text`), with and
without an earlier answer card on screen. Start tapping after the shortcut command returns.
The editor must not change, and every tap after the prompt accepts the first one must arrive.

## Settings

On the userdebug emulator only, the Settings activity includes its current
fragment class in the root accessibility node. Phone Use checks that the
window belongs to the system Settings app and checks this marker on every
read. The [supported pages](../../apps/PhoneAgent/src/org/jesusos/phoneagent/SettingsScope.java)
include Display, Sound, Battery and Date & time. Unrecognized screens,
permission management and Settings dialogs require a manual handoff. The
separate [Settings patch](../patches/packages_apps_Settings.patch) updates theme
resources and adds WireGuard controls to the VPN screen.

## Contacts

Only on the x86_64 userdebug phone, Contacts delays its notification permission
request until import or export. When inserting a contact without a storage
default or another writable account, Contacts uses the device for that insert.
It leaves existing choices alone. This also applies to manual inserts on the
test image. The controller never chooses accounts or grants Android permissions.

## Lock screen

A standard lock screen shortcut in the bottom left, for the owner only. Touch and hold it, as with
every other shortcut.

- Starts `org.jesusos.assistant/.LockAskActivity`, action `org.jesusos.assistant.LOCK_ASK`, with
  `NEW_TASK | CLEAR_TASK` and no data or extras. A secure lock screen stays locked.
- After a reboot Android asks for the PIN first, because app storage is still encrypted.
- Hidden unless that activity is exported, enabled and part of a system app.
- Give the activity its own `taskAffinity`. `CLEAR_TASK` would otherwise close the assistant's or
  T3 Code's open screens.
- Class `com.android.systemui.keyguard.data.quickaffordance.AskAgentQuickAffordanceConfig`, shortcut
  ID `ask_agent`, slot `bottom_start`. For UI tests: view `com.android.systemui:id/start_button`,
  description "Ask the agent".
- It is only the default. A shortcut the user already picked for that corner is kept.
- With the JesusOS theme the lock screen has no default shortcuts, so pick this one in Settings. It
  stands above Emergency.

## Camera

The integrated x86_64 phone stages an Aperture resource overlay from `overlay/`.
Goldfish assigns virtual-scene cameras IDs starting at 10. Aperture normally
hides cameras other than 0 and 1, which can leave only the emulated front
camera available. The overlay allows the virtual rear camera on this product.

An **Ask** button in the regular camera. View `org.lineageos.aperture:id/askButton`, description "Ask
the agent about this view".

- Starts `org.jesusos.assistant/.CameraAskActivity` for a result, action
  `org.jesusos.assistant.CAMERA_ASK`, with no launch flags.
- Extra `frame`: a JPEG `byte[]` of what the viewfinder shows, upright and mirrored like the preview,
  at most 1024 pixels on the long side and 300 KiB, without metadata.
- To get a new view, return `RESULT_OK` with action `org.jesusos.assistant.REFRESH_FRAME` and a
  `String` extra `session`. The viewfinder shows for 1.5 seconds, then the activity opens again with
  a new `frame` and the same `session`. Any other result ends it.
- If the user leaves during those 1.5 seconds nothing is sent, and the assistant is not told. Expire
  the session.
- Not offered by the lock screen camera, the QR scanner shortcut or a capture request from another
  app, nor to other users. Disabled while capturing or recording.
- Frames stay in memory. Nothing is written to storage or the gallery.

### Look and Pro mode

`camera.patch` gives the camera the JesusOS look. It moves the Ask button, so it needs
`packages_apps_Aperture.patch` under it. `ui/apply.sh` applies neither. Without the theme the camera
uses the phone's own palette and font.

- **Picture.** A thin frame exactly around the picture, 4:3 or 16:9. Double tap to switch cameras;
  TalkBack has an action for it. Dragging after the second tap still zooms.
- **More settings.** Tap the title in the frame for aspect ratio, effects, grid, video options and
  the camera's settings page. The lens buttons go while these are open.
- **Photo and video.** One line with what the camera uses now. Tap flash or timer to change it, and
  touch and hold flash for the torch. Ask is a tile beside the shutter.
- **Pro.** Tiles for sensitivity, exposure time, exposure compensation, flash and timer. Each opens
  a slider of ten squares. Tap its name, the picture or Back to return. Ask isn't shown here.

Pro only shows what the camera reports. Sensitivity and exposure time need `MANUAL_SENSOR`. Most
cameras can't measure one of them when the other is set. Then the other stays at its last value, and
**auto** on either one returns both. Flash and exposure compensation are off while both are set by
hand, and a torch that was on goes off. Exposures stop at one second, even if the sensor can expose
longer, because the preview can't be faster than that. Sensitivity and exposure time last until
another camera or mode is chosen. Exposure compensation returns to 0 each time the camera starts
again, for example after a look at the last photo or a new aspect ratio.

An app that asks for one photo or video gets that mode, and a swipe doesn't change it.

In a window that is too short for everything, the controls stay at the bottom and cover the picture.
If that isn't enough, first the title and the sliders in the picture go, then the lens buttons, then
the settings. The modes, the shutter and Ask stay.

`tests/ProExposureTest.java` and `tests/CameraLayoutTest.java` check these rules. They need Java 21.
Compile them against Aperture's classes and the Kotlin standard library.
