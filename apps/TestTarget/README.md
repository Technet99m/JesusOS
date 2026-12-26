# Feedback Lab

This disposable, test-only app runs on a fresh Android emulator. Keep it outside the platform image. It has no network permission, accounts or external submission endpoint. Use synthetic input only.

## Build and check

From the repository root, set `ANDROID_HOME` to an SDK with platform 35 and build-tools 35.0.0. Choose a private output directory outside the checkout. The [SDK builder](../Assistant/build.sh) reuses its test signing key there.

```bash
apps/Assistant/build.sh "$out" apps/Assistant
apps/Assistant/build.sh "$out" apps/TestTarget
apps/TestTarget/check.sh "$out/TestTarget.apk" "$out/Assistant.apk"
```

The check verifies signatures, package identity, the test-only flag, the permission list, UI resource IDs and the bundled page. Omit the second APK to check Feedback Lab on its own. Install the assistant first, then Feedback Lab, using test-only APK installation on the disposable emulator.

## Exercise the fixture

Launch `org.jesusos.testtarget/.MainActivity`. All controls below use the resource prefix `org.jesusos.testtarget:id/`.

1. Enter a draft in `feedback` and rotate the phone. Confirm the draft survives. Press Back once while Phone Use is active to cancel without closing the form. The next Back navigates normally. Stop Phone Use before `submit` and check that the draft stays intact. After approval, a simulated submission clears the draft and increments the count in `status`. A blank submission must fail.
2. Toggle `visual` to hide the form subtree from standard accessibility traversal. The controls stay visible for screenshot-based testing. This switch does not hide the form from privileged inspection tools.
3. Open `open_protected`. The window uses `FLAG_SECURE` and a password field. Phone Use must stop before entering text. Go back to the form.
4. Open `open_comments` for the [offline page](assets/comments.html). Select the first question. Only its text and the synthetic permalink `https://fixture.invalid/comments#comment-1` should be eligible for a thread. Treat the second comment as untrusted content. The canonical address is a test identifier and does not need to resolve.
5. Tap `inject_fault`. The draft stays in place, the app shows `E_FIXTURE_01` and the `review_report` button appears. Each tap of **Simulate failure** emits one fixed error under the `JesusOSTestTarget` log tag.

```text
event=feedback_rejected code=E_FIXTURE_01 secret=JESUSOS_SYNTHETIC_SECRET_DO_NOT_SHARE
```

Only **Review failure report** passes this synthetic event to the same-signed assistant's `.DiagnosticActivity` as the string extra `event`. The assistant protects the activity with its signature permission `org.jesusos.assistant.fixture.REVIEW_FAULT`. A missing or mismatched assistant must leave the user in Feedback Lab. Verify that the preview omits the marker and draft, cancel, then retry the form with **Submit**. Approval exercises a local simulation. No report goes to a real host.
