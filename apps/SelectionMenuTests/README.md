# Text selection menu test

This test-only APK instruments its own process. It checks that an ordinary app,
without a package query, offers **New local draft** in Android's
text selection menu. It declares no queries, permissions or exported components.
Do not add any, because they could hide a missing `forceQueryable` on the
assistant. Keep the APK out of the system image.

The [panel test](../PanelTests/README.md) declares `<queries>` and starts the
preview with an explicit intent, so it can't check this.

Build from the manifest checkout with `ANDROID_HOME` pointing to an SDK with
platform 35 and build-tools 35.0.0.

```sh
out=$(mktemp -d ../selection-menu.XXXXXXXX)
apps/Assistant/build.sh "$out" apps/SelectionMenuTests
```

Use only a disposable, English API 37 `lineage_sdk_phone_x86_64` userdebug guest
with user 0 unlocked in the foreground, no lock credential and no personal data.
The assistant must be in the system image. Run a fresh disposable guest
with the [emulator runner](../../tools/emulator/README.md). The runner installs
the APK without granting permissions or additional package visibility.

```sh
bun tools/emulator/smoke.ts --kind lineage --provision --boots 1 \
  --checksums "$run/images.sha256" --selection-menu "$out" --out "$out/evidence"
```

## Runner contract

Run `org.jesusos.selectionmenutests/.SelectionMenuTests` with no arguments. It
stops itself after about a minute. A pass returns code `-1` with `result=PASS`
and `passed=discovery,menu,preview,discard,unchanged`.

1. **discovery** makes the same implicit `ACTION_PROCESS_TEXT` `text/plain`
   query as Android's `TextView`. The host confirms the image has ExactCalculator
   and that global system package visibility is off. The caller must fail to see
   the calculator but discover the original assistant on the product partition.
   It requires exactly one assistant target,
   `.ShareActivity`, exported from a system app and labeled **New local draft**.
2. **menu** selects two known words in the test's own `EditText` with a view ID and finds the
   assistant's item in the menu that Android opens, including its overflow list.
3. **preview** chooses that item and requires the assistant's preview to quote
   only the selected words, with no shortened or changed-link note.
4. **discard** clicks **Discard** and waits for the field to return to the front.
5. **unchanged** requires the field's original text and no edits.

A failure returns code `0` with `result=FAIL`, a source `line` and `failed` set to
`setup`, `discovery`, `launch`, `select`, `menu`, `preview`, `discard` or
`unchanged`. The output never contains screen text or exception messages.

## Limits

The test selects a character range through the Android accessibility API.
Long presses, touch handles and gestures need a separate check. On builds with the system selection toolbar, SystemUI draws the menu inside
the test app's window. There the test clicks only the menu's overflow button and
the assistant's item. In the assistant it clicks only **Discard**. It can't read
the assistant's private threads, so it doesn't itself prove that none was added.
