# Emulator fixture instrumentation

This SDK-only runner checks the real Android UI of [Feedback Lab](../TestTarget/README.md) and the [assistant fixture](../Assistant). It uses fixed actions and synthetic inputs. The assistant simulates the model, linked machine and report recipient. Passing these checks does not establish native T3 hosting, remote delivery or production Phone Use.

## Run on a clean emulator

Use an unlocked, disposable English-language emulator with fresh app data and no accounts. The runner leaves two phone threads and one linked thread on the emulator. Reset it to the clean state before repeating. Keep all three test-only APKs and their signing key outside the OS image.

Set `ANDROID_HOME` and choose a private directory `$out` outside the checkout. From the repository root, run the following commands.

```bash
for app in Assistant TestTarget FixtureTests; do
    apps/Assistant/build.sh "$out" "apps/$app"
done
apps/TestTarget/check.sh "$out/TestTarget.apk" "$out/Assistant.apk"
```

Install the test-only APKs in that order on the isolated emulator. Start the instrumentation with a 150-second host deadline using this Android shell command.

```sh
am instrument -w -r org.jesusos.fixturetests/.FixtureTests
```

The runner verifies the two apps' test-only flags and shared signing identity. It fills the form, injects a failure, checks both redacted previews, cancels and reopens the report, approves a simulation, then retries the form. Cancelling must not start the recipient process, and binding to it from the test app must fail. After approval, the runner checks that the receipt came through a separate Assistant process and that a lookup returns the original receipt. It invokes the assistant, stops a pending turn, checks draft isolation across two local threads and a simulated linked thread, retries a turn and reopens the panel.

The `shade` case opens the notification shade over the diagnostic preview with the build fingerprint included. It checks that the shade took focus and the recipient process stayed absent. Approval is disabled for 700 ms whenever focus returns. After dismissal the runner observes the disabled button and waits for it to become available again. The same window must show the original notice, report and checked option. The runner then cancels. Only the next review can send to the simulation. The test reads window focus from `dumpsys window displays` and keeps the window text out of the results.

For the linked thread, it selects one passage of a sample comment, checks the cleaned quote and link, then reviews and sends the request. It force-stops the Assistant and confirms that its process has ended before checking each saved state: draft, unsent, offline, interrupted and cancelled. Its linked thread shell commands are `pidof`, `am force-stop` and `am start`, all on the Assistant fixture. The linked thread checks do not cover screen lock, focus loss or approval expiry.

Require exactly these result fields in either order, followed by the final code. A successful shell exit alone is insufficient.

```text
INSTRUMENTATION_RESULT: result=PASS
INSTRUMENTATION_RESULT: passed=form,preview,shade,cancel,approval,retry,assistant
INSTRUMENTATION_CODE: -1
```

On failure, retain only the fixed `failed` stage and result code. Treat missing output or timeout as a failure. The runner accepts no scenario, package or user input arguments and takes no screenshots.
