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

For a separate stock SDK run, also build the panel with
`apps/Assistant/build.sh "$out" apps/JesusAssistant`. The Lineage run requires
the panel in the system image. Add `--panel "$out"` to the corresponding smoke
command. The runner checks the install location and system Assist invocation,
then runs both phases on the same guest.

1. **Before reboot** the test saves a synthetic offline request in thread 1,
   stops it and retries. In thread 2 it cancels a clock request, retries,
   approves it once and enters a different draft. It switches between threads
   and leaves a clock request awaiting approval in thread 3.
2. **After reboot** the test requires an increased Android boot count. It checks
   that thread 3 is still selected with the request stopped, the first two
   drafts remain distinct and only thread 2 contains the original clock result.

The test keeps the boot count and synthetic clock result in its own private
preferences until both phases succeed. It reports fixed phase, case and failure
labels. A pass requires the full case list for each phase, `result=PASS` and
instrumentation return code `-1`. Use a new disposable run to start over.
Never commit or share the output directory, which also holds a local signing key.
