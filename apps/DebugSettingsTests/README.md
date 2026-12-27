# LineageOS debugging switch test

This test-only APK instruments its own process and uses Android UI automation to
operate the system Settings app. It requests no permissions. Keep it out of the
system image and use it only with the [emulator runner](../../tools/emulator/README.md)
for a separate, disposable [WireGuard run](../../networking/wireguard/README.md).

Build from the manifest checkout with `ANDROID_HOME` pointing to an SDK with
platform 35 and build-tools 35.0.0.

```sh
out=$(mktemp -d ../debug-settings.XXXXXXXX)
apps/Assistant/build.sh "$out" apps/DebugSettingsTests
```

Pass `--debug-settings "$out"` to the runner. Keep the directory private because
it contains a local signing key. Use a fresh, provisioned English API 37
`lineage_sdk_phone_x86_64` userdebug guest with user 0 in the foreground,
no lock credential and no personal data.

## Runner contract

The runner returns to Home before each invocation of
`org.jesusos.debugsettingstests/.DebugSettingsTests`. It reads the current
Developer options state and passes `-e developer enabled` or
`-e developer disabled` alongside `-e action`.

| Action       | Required initial state                        | Expected result              |
| ------------ | --------------------------------------------- | ---------------------------- |
| `enable`     | Rooted debugging off                          | `rooted_debugging=on`        |
| `disable`    | Developer options and Rooted debugging on     | `rooted_debugging=requested` |
| `verify_off` | Developer options on and Rooted debugging off | `rooted_debugging=off`       |

A row search can wait once if the list cannot scroll yet or if Settings
rejects a scroll or show-on-screen request. No action is sent to a list
that reports it cannot scroll.
The driver waits for the UI to settle, then checks the same Settings window
and screen again within the original search limits. It never retries a tap.

Only `enable` can start with Developer options disabled. In that case it taps
**Build number** seven times in **About emulated device** and waits for the
Settings confirmation. The test checks the exact **Rooted debugging** title,
summary and switch state, then reopens Developer options after enabling the switch.
If the application window disappears from the accessibility list after this tap,
the driver waits up to 1.5 seconds for the original focused Settings window.
A different window or an active overlay fails the check.
A disable result only acknowledges the tap.
It leaves the Developer options master switch on to preserve the debug bridge.

A pass requires `result=PASS`, the requested `action`, the expected
`rooted_debugging` value and instrumentation code `-1`. Failures report
`result=FAIL`, a fixed `failed` stage and source `line` with code `0`.
Switching off may restart the bridge before the result arrives. After
reconnecting, always run `verify_off` without repeating the tap. Discard the
guest after the run, including on failure.
