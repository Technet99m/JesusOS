# Assistant panel reboot test

This test-only APK instruments itself. It opens the real
`org.jesusos.assistant` panel with an explicit Assist intent and interacts
through Android's UI automation API. It requests no permissions. Keep it
out of the system image.

Use the [emulator runner](../../tools/emulator/README.md) on a fresh, unlocked
English emulator with no existing assistant or personal data. Set
`ANDROID_HOME` to an SDK with platform 35 and build-tools 35.0.0. From the
manifest checkout, build the test APK into a private directory.

```sh
out=$(mktemp -d ../panel-test.XXXXXXXX)
apps/Assistant/build.sh "$out" apps/PanelTests
```

For a separate stock SDK run, install platform 37 for the assistant resources or point `JESUSOS_ANDROID_JAR` at the platform tree’s `prebuilts/sdk/37.0/public/android.jar`. Build the panel with
`apps/Assistant/build.sh "$out" apps/JesusAssistant`. The Lineage run requires
the panel in the system image. Add `--panel "$out"` to the corresponding smoke
command. The runner checks the install location and system Assist invocation,
then runs these phases in order on the same guest.

1. **Before reboot** the test saves a synthetic offline request in thread 1,
   stops it and retries. In thread 2 it cancels a clock request, retries,
   approves it once and enters a different draft. For thread 3 the test shares
   `/time` with a separate source link. **Include source link** starts checked.
   The test removes the cleaned link, restores it and removes it again, checking
   the exact preview and link warning each time. It chooses **Create draft**.
   The read-only quote must match the final preview and keep the link warning.
   The instruction must be blank and editable,
   with **Save offline** disabled and no clock shortcut, approval or history.
   The test types a separate instruction, saves it offline, stops it, retries
   and checks both fields after switching threads. It leaves a clock request
   awaiting approval in thread 4. A pass reports
   `passed=offline,stop,retry,threads,cancel,approve,pending,quoted,source`.
2. **After reboot** the test requires an increased Android boot count. It checks
   that thread 4 is still selected with the request stopped, the first two
   drafts remain distinct and only thread 2 contains the original clock result.
   Thread 3 must retain its source-free quote, link warning, instruction and
   offline status without replay. The driver edits the restored instruction,
   saves it offline and then restores the earlier instruction with the same
   quote. A pass reports `passed=reboot,drafts,history,no_replay,paired,omitted`.
3. **Share** checks the text share target, verifies that no preview appears for
   two invalid shares, and tests discard, leaving for the home screen and one
   confirmed draft. The test leaves **Include source link** checked. Thread 5
   must retain the cleaned link in its non-clickable, read-only quote and keep
   the instruction blank. Android must refuse an attempt to edit the quote.
   The first four threads must stay unchanged.
   A pass reports `passed=resolve,reject,discard,leave,confirm,isolated,readonly`.
   Recents and the browser's own share menu need separate device checks.
4. **Selection** (`-e phase selection`) must follow Share. A test activity
   offers styled text with `ACTION_PROCESS_TEXT` through a real
   `startActivityForResult` call. The test checks the target, rejects a missing,
   wrongly typed, link-only or other action's extra, then discards, leaves and
   confirms. The selection has no source link, so the preview must omit the
   checkbox. Every call must return exactly one `RESULT_CANCELED` without data,
   and the first five threads must stay unchanged. In thread 6 the test checks
   the selection quote and blank instruction, then types `/time` and approves
   a fresh request. Only the instruction clears. The quote and single clock
   result must survive switching threads. The test rechecks the earlier threads after approval. A pass reports
   `passed=resolve,reject,discard,leave,confirm,result,isolated,instruction`.
   The [editor test](../SelectionMenuTests/) checks the system selection
   menu separately.

**Interrupt** (`-e phase interrupt`) runs alone on another fresh Lineage
emulator, with no earlier phase and nothing saved in the panel. It leaves a
clock request awaiting approval, then interrupts it with the notification
shade, Home, a turn to landscape and the lock screen. Each time the test first requires that the
shade, the launcher, the new orientation or the screen-off lock was reached, all before
the approval could expire. The panel must then show the request stopped, with
no approval button and no history. The turn is checked while still in
landscape, because turning back interrupts the panel again. After Home the
test checks the focused launcher twice. Before opening anything else it
requires a paused or stopped panel, or the absence of a live share preview.
With the shade open, the panel must remain resumed and an open preview
must disappear. The test waits for focus to return to the original panel or
caller without launching either. An offline draft must survive the same
loss of focus without changing its status.

The same four interruptions then hit a share preview and a selection preview.
Each preview must close without creating a draft, each selection call must
return one `RESULT_CANCELED` without data, and thread 1 must remain the only
thread. The test never taps **Run once** or **Create draft**. A pass reports
`passed=offline,shade,home,rotate,lock,share,selection,isolated`.

Use `--boots 1 --provision --checksums FILE --interrupt "$out"` on the integrated
image. This test refuses a device with a credential. It temporarily enables
swipe lock if needed. It checks that the screen wakes, the keyguard closes
and the original rotation and swipe lock settings return. Failures report
the stage, a source line when available, and restoration status. A killed process
can prevent cleanup. Always discard the disposable guest after this check.

The test keeps the boot count and synthetic clock result in its own private
preferences until the first two phases succeed. It reports fixed phase, case and failure
labels. A pass requires the full case list for each phase, `result=PASS` and
instrumentation return code `-1`. Use a new disposable run to start over.
Never commit or share the output directory, which also holds a local signing key.
