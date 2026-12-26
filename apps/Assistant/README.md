# JesusOS assistant fixture

Use this test-only APK on an unlocked, disposable emulator with synthetic input. It registers an Android assist activity and a launcher entry. The panel accepts typed requests, keeps separate local histories and sends a quoted comment to a simulated linked T3 host. The model, linked host and diagnostic receipt are local simulations. The app requests no permissions and never reads the invoking app’s context.

The fixture does not implement native T3 hosting, inference, OAuth, microphone input, global button bindings or Phone Use. Keep it out of product packages. The optional Soong module `JesusAssistantFixture` is a test helper.

## Build and verify

Use Linux, Bash, JDK 17 or 21, OpenSSL, `flock` and an Android SDK with platform 35 and build-tools 35.0.0. Set `ANDROID_HOME` and run from the repository root.

```bash
out=$(mktemp -d ../jesusos-fixtures.XXXXXXXX)
apps/Assistant/build.sh "$out"
apps/Assistant/check.sh "$out/Assistant.apk"
```

The builder keeps intermediates, a local test signing key and its password in the private output directory. Reuse that directory for [Feedback Lab](../TestTarget/README.md) and the [instrumentation runner](../FixtureTests/README.md). Never publish or commit those files. The check verifies the APK signature, test-only flag, assist registration and permission policy. It also runs the JVM tests for thread recovery, linked requests and report approval.

## Try the panel

Install the test-only APK on the emulator. Open **JesusOS demo** or invoke `android.intent.action.ASSIST` with the component `org.jesusos.assistant.fixture/.AssistActivity`. An explicit launch tests the panel independently of the system’s default assistant setting. A locked screen blocks opening it.

1. Choose **JesusOS · This phone**, type a sample request and press **Send**. During the five-second simulation, press **Stop**. Check that **Retry** offers the original draft.
2. Open **Threads → New thread**. Choose **JesusOS · This phone** again and type a different draft. Return to the first thread through **Threads** and retry. Only the first thread should gain a reply.
3. Turn on **Threads → Simulate offline model**. Send a new draft, close the panel and reopen it. The draft should remain available. Turning the simulation back online requires a separate retry.
4. Switch threads or leave the panel during a pending turn. Reopen the thread and verify that no automatic reply appears. Restarting with an interrupted turn also requires an explicit retry.

## Try a linked thread

1. Open **Threads → New thread** and choose **Render farm · Simulated**.
2. Select part of the sample comment and press **Quote selection**. The preview shows only that passage and a shortened page link.
3. Choose a project, type an instruction and press **Review before sending**. The request is now saved but not sent.
4. Press **Send**. During the three-second delay, **Cancel request** stops it before it reaches the simulated host.
5. To see failures, open **Threads** and turn on **Simulate offline host** or **Simulate signed out**, or choose **Lose the next reply**. Then send and retry.

A sent request continues if you close the panel, and its result is saved. If the process ends first, the request returns as not confirmed and waits for you to check, retry or cancel. The simulated host forgets its threads when the process ends, so a later check finds nothing and a follow-up to an earlier thread is refused.

The page link and comment are fixed samples. The panel does not read other apps or open the thread link. See [Linked threads](LINKED.md) for the request states.

## Storage

Linked requests and unsent linked drafts use their own private preferences, separate from phone threads. Each profile keeps up to 16 linked threads.

Each Android profile also keeps up to eight phone threads in private preferences with backup disabled. Each thread holds up to 16 completed turns and a draft of up to 512 UTF-16 code units. **Threads → Delete this thread** asks for confirmation before removing the selected history and draft.

[Feedback Lab](../TestTarget/README.md) opens the separate diagnostic preview through a signature-protected activity. Only a same-signed fixture can request a preview. The user can inspect the fixed failure report, optionally include the build fingerprint, then cancel or approve.

Approval sends exactly the displayed text to `DiagnosticService`, a private service in this app's `:diagnostics` process. It stands in for a development thread and returns a fixed test diagnosis. Nothing leaves the phone or is written to storage.

- Each approval binds one request ID to the recipient, text and a two-minute deadline from opening the review. The screen checks them again just before sending. The service checks them again on receipt, along with the caller's UID, which includes the Android user.
- The service accepts only the known report format. It refuses changed or expired requests and any request received while the phone is locked.
- **Check receipt** looks up the original receipt by request ID and digest. Once delivery has been attempted, the screen cannot resend the report. A missing receipt leaves the outcome unconfirmed. The service holds up to 16 unexpired receipts in memory and refuses new requests when full. They disappear when the review closes or the recipient process ends. A failed lookup keeps any confirmation already shown on the review screen.
- Locking the phone, leaving the screen or touching it through an overlay closes the review and drops an unsent request. Closing cannot recall a request already delivered to the simulation.
