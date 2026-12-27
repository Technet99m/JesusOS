# Linked thread transport test

This test-only APK runs the unmodified [linked-thread client](../Assistant/LINKED.md) on an emulator and connects it to a synthetic HTTP host. It exercises Android's `org.json` and `HttpURLConnection`, plus `PreferencesRequestStore`. It has no activities, services, receivers or providers, and requests only `INTERNET` in its manifest. On Android 17 the platform can implicitly add `ACCESS_LOCAL_NETWORK` for older targets. The test checks the implicit flag and refuses any other additional permission.

The `HttpT3` adapter is not a T3 client. It sends JSON-RPC 2.0 `tools/call` requests without MCP initialization, server-sent events (SSE) or authorization. The only address it accepts is `http://10.0.2.2:PORT/fixture/NONCE`, the emulator's alias for the host's loopback interface. All content is synthetic.

## Build and check

Use JDK 21, Android platform 35 and build-tools 35.0.0. Set `ANDROID_HOME` and choose a private directory outside the checkout.

```sh
apps/LinkedTests/build.sh "$out"
apps/LinkedTests/check.sh "$out" "$android_source/libcore/json/src/main/java/org/json"
```

The build stages private copies of the client sources, compiles them against the SDK stubs, and packages them with [`apps/Assistant/build.sh`](../Assistant/build.sh). The result is `$out/LinkedTests.apk`. Intermediate files are kept.

The host check needs Android's `org.json` sources. It runs all three phases on the JVM with an in-memory store and a loopback server, then repeats them with bad replies or altered snapshots, including another session or a damaged follow-up. A rejected follow-up snapshot must cause no request and stay unchanged. It takes about 15 seconds. Run `bun test tools/emulator/linked.test.ts` for the host's command, traffic and result checks. Only the emulator run exercises process death and disk persistence.

## Run

Add `--linked "$out"` to the [emulator smoke command](../../tools/emulator/README.md). The runner installs the test APK on a disposable emulator and keeps one temporary host on loopback through all three instrumentation calls. Each call has a 90-second timeout and requires unlocked user 0. All calls use the same port (1024 to 65535) and fresh nonce (32 lowercase hexadecimal characters).

The runner performs these steps in order.

1. Run the `launch` phase. It clears the test app's private store, sends the first three requests and leaves the uncertain launch on disk.
2. Check the launch report and the host's first three requests. Force-stop only `org.jesusos.linkedtests` for user 0 with a 10-second timeout. The host rejects premature lookups.
3. Run the `recover` phase with the first PID. Require a different PID. Before request 4, check that the saved state is literally `UNCERTAIN` and belongs to this fixture run. The client otherwise converts a saved `SENDING` to `UNCERTAIN` during loading. Check the restored destination, request ID, instruction, quote and lack of a bound thread.
   This phase finds the thread, then sends the follow-up `req2`. The host commits it but answers 503. The phase leaves the uncertain follow-up on disk.
4. Check the recovery report and requests 4 and 5. Force-stop the test app again.
5. Run the `retry` phase with the PID of `recover`. Require a different PID. Before request 6, compare every saved value with the expected snapshot, including both request IDs, both instructions, the original session, destination, quote, bound thread and link, and an `UNCERTAIN` follow-up that may have been delivered. Check that the client offers no lookup for it. On a copy in memory, check that the client refuses to send it from another session. Then retry explicitly with the same request ID and arguments.
6. Verify the last two requests and close the host. Only a successful `retry` clears the test store. After an interruption, start the full test again with a fresh host.

Each phase must report `result=PASS`, its phase name, a positive `pid`, the same `local_network` value (`implicit` or `absent`) and a final `INSTRUMENTATION_CODE: -1`. The required `passed` values are `links,projects,lost`, `restore,reconcile,followup_lost` and `restore_followup,retry,read`. The smoke event `Linked requests` records all three PIDs in order, `restored` and `followupRestored` as `UNCERTAIN`, one delivery and the seven verified calls.

On failure, `result=FAIL` comes with `failed`, which is `setup`, `restore`, `restore_followup` or a stage below, and `line`. The line is in `LinkedTests.java` for `setup` and otherwise in `Scenario.java`. An unknown line is 0. No exception or reply text is reported.

## Sequence

The app sends exactly seven requests, with JSON-RPC IDs 1 to 7. The host must check their order and arguments.

| Stage           | Tool                   | Requires                                                                      |
| --------------- | ---------------------- | ----------------------------------------------------------------------------- |
| `links`         | `t3_environment_links` | One reachable host, `lab`.                                                    |
| `projects`      | `t3_project_list`      | One project and no further page.                                              |
| `lost`          | `t3_thread_launch`     | The host accepts `req1` but answers 503. The request is saved as uncertain.   |
| `reconcile`     | `t3_thread_list`       | The second process finds the thread for `req1` without a second launch.       |
| `followup_lost` | `t3_thread_send`       | The host commits `req2` but answers 503. The follow-up is saved as uncertain. |
| `retry`         | `t3_thread_send`       | The third process repeats `req2` exactly, and the same thread accepts it.     |
| `read`          | `t3_thread_read`       | One complete agent message, `Fixture complete`.                               |

Each call uses one direct connection, with no proxy, redirects or retries. Connecting and each read may take 5 seconds, and a call is cut off after 10. Replies must be valid UTF-8 JSON of at most 16 KiB. Any other failure also fails `lost` or `followup_lost`, because only a 503 shows that the host answered.

## Limits

- A pass says nothing about real T3 authentication, MCP sessions, TLS or schema compatibility.
- Each process boundary follows a committed 503 outcome. Crashes during writes and guest reboots are outside this test.
- The local session name limits which saved requests can be reconciled. It is not sent, so the host cannot check it.
- One message after the retry shows that the synthetic host deduplicates `req2`. It does not show that a real T3 host does. The author and truncation flags are supplied by the fixture.
- The follow-up reply names no project. The adapter checks its host and thread only.
- The adapter treats every sent launch as lost, because the fixture has no successful launch reply.
