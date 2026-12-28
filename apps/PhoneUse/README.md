# Phone Use demo

This test-only app fills in one form in [Feedback Lab](../TestTarget/README.md) under user control. It exercises consent, a visible stop, revision-bound input and separate confirmation over real Android IPC. The steps follow a fixed script with no AI model. Neither app has network access.

Keep the demo and Feedback Lab on a disposable emulator, outside the OS image. The demo requires Android 14 or later.

## Session

1. **Phone Use demo** shows the scope and the text to enter. Only a tap on **Allow for 2 minutes** starts a session. Notifications must be allowed so that Stop stays available.
2. A foreground service opens Feedback Lab, provided the consent screen is still in front. A **Stop** bar appears above the form. The service waits two seconds before each input.
3. The service reads the form, fills it in and reads it again to verify the text.
4. A private confirmation screen shows the target, effect and exact text. Phone Use has no way to press its buttons. Touches on **Submit simulation** are ignored while another app covers any part of the screen, as they are on **Allow for 2 minutes**.
5. After approval, the service checks that nothing changed, presses **Submit** once and verifies that the count rose by one.

Any surprise ends the session. This includes touches and key presses in Feedback Lab, a lost window focus, another screen, any rotation, locking or turning off the screen, dismissing the notification, an existing draft, a protected or hidden form, a crash and a timeout. Each move between the two apps has to finish within about five seconds. There are no retries. A draft already entered stays in the form. If the session ends around the submission, the result says that it may have gone through.

## Boundaries

- [`PhoneUseBridge`](../TestTarget/src/org/jesusos/testtarget/PhoneUseBridge.java) in Feedback Lab offers five requests besides opening a session: read the form, fill it once, open the confirmation, submit once and close. It has no coordinates, arbitrary controls or access to other apps.
- A signature permission protects the bridge. It also checks the caller's package, signature, test-only flag and user on every message, and ends the session if the caller dies. Phone Use checks Feedback Lab's signature and test-only flag before connecting.
- Each look at the form issues a revision, valid for one input. The bridge checks the revision, contents, focus, rotation, lock state and Stop bar on the UI thread immediately before acting. It applies the consent screen's text rules to every fill. Stop runs on the same thread, so no input can follow it. Phone Use separately checks the lock state before every step.
- Phone Use is trusted to obtain approval. The bridge requires that the confirmation opened and closed over an unchanged form, but it cannot see which button the user pressed.
- Neither app uses an accessibility service, overlay, debug shell or privileged permission. The test runner uses `UiAutomation` to play the user.

## Build and check

From the repository root, set `ANDROID_HOME` and choose a private directory `$out` outside the checkout. Use the same directory for every app so that they share a signing key.

```bash
for app in TestTarget PhoneUse PhoneUseTests; do
    apps/Assistant/build.sh "$out" "apps/$app"
done
apps/PhoneUse/check.sh "$out/PhoneUse.apk" "$out/TestTarget.apk" "$out/PhoneUseTests.apk"
```

The check verifies the signatures, permissions and message numbers, then runs the session and revision tests on the host.

## Run on an emulator

Use an unlocked, disposable emulator with no accounts. Install `TestTarget.apk`, `PhoneUse.apk` and `PhoneUseTests.apk` in that order as test-only APKs. Feedback Lab defines the permission, so it comes first. Run this Android shell command with a 420-second host deadline.

```sh
am instrument -w -r org.jesusos.phoneusetests/.PhoneUseTests
```

Require exactly these result fields in either order, followed by the final code.

```text
INSTRUMENTATION_RESULT: result=PASS
INSTRUMENTATION_RESULT: passed=access,complete,deny,back,stop,takeover,rotation,half_turn,home,shade,confirm_home,confirm_shade,approved_home,approved_shade,approved_stop,approved_back,notification_stop,draft,lock,confirm_lock,approved_lock
INSTRUMENTATION_CODE: -1
```

`confirm_shade` opens the notification shade over a pending confirmation. It verifies the shade has focus and the Stop notification is still present. After dismissing the shade, it requires the same confirmation window and the exact original text. The runner observes the disabled approval button before it becomes available again. It chooses Deny and verifies the original draft remains without a submission. The separate `approved_shade` case opens the shade during the pause between approval and submission. The session must stop and the draft must remain unsent.

The runner captures the draft before leaving the form and checks it on return and again after the input delay. `approved_back` presses Back once Feedback Lab regains focus after approval. The form must stay visible with the draft intact, a user cancellation and no submission. The test does not reopen Feedback Lab after Back.

`takeover` waits for the Stop bar and the noninteractive status area to settle in the focused Feedback Lab window. It verifies the draft is empty and that Feedback Lab owns the touch point. It injects one tap there and requires cancellation before any fill. A missed tap fails the test without a retry.

`notification_stop` captures the notification posted for that session through a notification accessibility event. It verifies the fixture's channel, title and single Stop action, checks that the immutable service action belongs to the signed test app and matches its dismissal action, then invokes that action during confirmation. It requires notification removal and a user cancellation. Use a guest that delivers notification accessibility events with Do Not Disturb off.

On failure, the runner reports `result=FAIL`, `failed=<test>_<step>`, `ended=<reason>` and code `0`. The step distinguishes a draft mismatch on return (`draft_return`) from a later change (`draft_late`), unexpected confirmation (`late_confirmation`) or submission (`submission`). The reason is a fixed word for the last result on the consent screen, such as `left` or `locked`. It can predate the failed test if that test never started a session. Opening the consent screen to inspect a failure may itself end an active session. Treat missing output or a timeout as a failure.

The runner can be repeated and accepts no arguments. It grants the notification permission, rotates the screen and locks the phone at the end, so the lock must not need a PIN. During the run it turns on the swipe lock and keeps the screen awake, then restores both settings.

## Not covered

The tests do not verify how SystemUI renders the Stop button, tap or swipe the notification, cover the screens with another app's window or kill either app mid-session. Going Home in the instant between approval and the form's return is only caught by a best-effort signal and the handoff limit.

General app control, screenshots and visual-only forms, long press, scrolling, other profiles and a trusted system confirmation all need the platform service described in the [plan](../../PLAN.md#3-phone-use).
