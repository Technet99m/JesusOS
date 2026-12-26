# Linked threads

This package sends a selected comment to a thread on a linked T3 host and continues that thread. It saves every request before sending, so a lost reply or a restart does not create a second thread.

**The host is simulated.** `SimulatedT3` keeps threads in memory, opens no connection and runs no agent. No real T3 transport exists yet. The panel uses this package through [`LinkedPanel`](src/org/jesusos/assistant/fixture/LinkedPanel.java).

## Connect it to the panel

```java
LinkedThreads book = PreferencesRequestStore.open(context);
T3Transport host = simulatedT3; // Keep one instance for the whole process.

LinkedThread thread = book.create(
        new Destination(environmentId, projectId),
        new Quote(selectedText, pageLink),
        instruction);
// Show the destination, quote.text, quote.permalink and instruction before this explicit send.
Call call = book.send(thread, sessionId);
if (call != null) {
    worker.execute(() -> {
        Reply reply = call.run(host);
        main.post(() -> { book.finish(call, reply); render(); });
    });
}
```

- **Threading:** run only `Call.run` on a worker. Use everything else from the main thread. Always pass the reply to `finish`, even if the activity has closed.
- **Session:** `sessionId` must be a stable, non-secret identifier. It is written to storage, so never pass a token. Pass null when signed out.
- **Destination:** let the user choose when it is unclear. The package has no default host or project, and a thread cannot change destination.
- **Follow-up:** call `book.followUp(thread, text)`, then `send` again. This works after the launch is accepted and the previous step is accepted or cancelled.
- **Errors:** `create`, `followUp` and `send` throw `IllegalStateException` if the request cannot be saved, and nothing is sent. `open` throws `IllegalArgumentException` for malformed data and leaves it on disk.

To demonstrate failures, call `addProject` on `SimulatedT3`, then use `setOffline`, `setLinked`, `setSession` or `failNext`. Its threads disappear when the process ends, so a check after a restart finds nothing in the app.

## Request states

| State          | What to offer                                                                   |
| -------------- | ------------------------------------------------------------------------------- |
| `READY`        | Send or cancel.                                                                 |
| `SENDING`      | Cancel.                                                                         |
| `ACCEPTED`     | Open `threadLink()` or follow up.                                               |
| `UNCERTAIN`    | Check, retry or cancel. Say that the request may have arrived.                  |
| `OFFLINE`      | Retry or cancel.                                                                |
| `REVOKED`      | Reconnect the host or sign in, then retry or cancel.                            |
| `FAILED`       | Retry or cancel.                                                                |
| `SESSION_LOST` | Look on the host yourself, then cancel. Sending again could create a duplicate. |
| `CANCELLED`    | Remove with `forget`.                                                           |

Retry by calling `send` again. It reuses the request ID, destination and session. `check` looks for a lost launch without creating anything, so it is safe to call after a restart. It returns null for follow-ups because T3 has no lookup for them. If a check finds nothing, the request stays uncertain because it may still be in flight.

`maybeDelivered()` can be true in any state except `READY`. When it is true for a cancelled request, say that the thread may still exist on the host. Cancelling stops local tracking and never stops remote work.

## What leaves the phone

The instruction and the quote stay separate until `Launch.message()` marks each quoted line as source material. Marking helps the agent tell them apart but cannot guarantee that it ignores a hostile comment.

Quotes and instructions lose control characters, direction marks and invisible spaces. Joiners stay only after non-ASCII letters, marks and emoji, which need them.

The link keeps its origin and path, plus a numeric comment ID such as `?id=42` or `#issuecomment-42`. User names, passwords and other parameters are removed. A path can still contain private text, so show the link before sending. Unsupported links become empty.

## Test

Set `ANDROID_HOME` to an SDK with platform 35 and use JDK 17 or 21. From the repository root:

```bash
out=$(mktemp -d ../jesusos-linked.XXXXXXXX)
apps/Assistant/tests/linked/check.sh "$out"
apps/Assistant/build.sh "$out"
```

The tests run on the host JVM with a simulated host, storage and preferences object. `apps/Assistant/check.sh` also runs them. The [instrumentation runner](../FixtureTests/README.md) covers the panel and Android's real preferences on an emulator. Nothing tests a T3 server.

## Before using a real host

- Confirm that `t3_thread_send` ignores a repeated `clientRequestId` in one session. The follow-up retry depends on this.
- Return `OFFLINE`, `REVOKED` or `FAILED` only when that attempt certainly did nothing. Return `LOST` for a timeout or any doubt.
- Refuse the call if the current session differs from the one passed in.
- Report the destination that the host returned. A mismatch leaves the request uncertain and does not attach the thread.
- Add progress through `t3_thread_read`. This package does not read replies from the thread.
