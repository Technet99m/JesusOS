# Tunnel lab UI tests

This test-only APK instruments its own process and drives the separate [Tunnel lab](../Manager/README.md) through Android UI automation. Build both APKs in the same private output directory. The runner checks the target package, matching signature, test-only flags, empty permission lists, unlocked primary user and emulator hardware before starting. It requires English labels and an empty profile list.

Install both `Manager.apk` and `ManagerTests.apk` with the test-package flag `-t` on a fresh disposable emulator. In its shell, allow 120 seconds for the following command.

```sh
am instrument -w -r org.jesusos.wgmanagertests/.ManagerTests
```

Require all three result lines.

```text
INSTRUMENTATION_RESULT: result=PASS
INSTRUMENTATION_RESULT: passed=invalid,review,save,independent,conflict,restore,remove
INSTRUMENTATION_CODE: -1
```

The test generates disposable profiles in memory and supplies them to the masked editor without reading its contents or using the clipboard. It checks invalid input, discarded approval, duplicate identity, two independent active simulations and a third profile with a conflicting route. It leaves the app with a fourth profile awaiting approval, reopens it, checks that only approved profiles returned stopped, then exercises deletion cancellation and verified removal. Reopening exercises the foreground lifecycle. It does not reboot Android or kill the process.

Failure output includes a fixed stage and the calling line in `ManagerTests.java`. A failed run can leave synthetic profiles in that emulator. Use a fresh disposable run for the next attempt.
