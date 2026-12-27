# Ask from the lock screen and the camera

Two platform patches that open the assistant. They do not need the JesusOS theme and can be applied
with or without it.

| Patch                          | Project                  | Base                                       |
| ------------------------------ | ------------------------ | ------------------------------------------ |
| `frameworks_base.patch`        | `frameworks/base`        | `a13cf5bff16adc794aabde96c1855f2851fcbd4f` |
| `packages_apps_Aperture.patch` | `packages/apps/Aperture` | `767ab91bf6cb1f77928752f24994a6deede6467e` |

```sh
for p in frameworks/base packages/apps/Aperture; do
  git -C PLATFORM/$p apply --check "$PWD/ui/ask/${p//\//_}.patch" &&
  git -C PLATFORM/$p apply "$PWD/ui/ask/${p//\//_}.patch"
done
```

Add `--reverse` to take them out. Both modules are already in the product image, so no `.mk` or
`Android.bp` changes are needed.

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
