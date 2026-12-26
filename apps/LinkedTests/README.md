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

The host check needs Android's `org.json` sources. It runs the same sequence on the JVM against a loopback server, then repeats it with bad replies. It takes about 15 seconds.

## Run

Add `--linked "$out"` to the [emulator smoke command](../../tools/emulator/README.md). It starts the temporary loopback host, installs the APK, supplies the port and a fresh nonce, verifies the six requests, then stops the host. Only synthetic values are accepted.

For reference, the runner uses these device commands with an unlocked disposable emulator. The instrumentation timeout is 90 seconds.

```sh
adb install -t "$out/LinkedTests.apk"
adb shell am instrument -w -r -e port "$port" -e nonce "$nonce" org.jesusos.linkedtests/.LinkedTests
```

`port` is 1024 to 65535. `nonce` is 32 lowercase hexadecimal characters. Require all of these lines.

```text
INSTRUMENTATION_RESULT: result=PASS
INSTRUMENTATION_RESULT: passed=links,projects,lost,reconcile,followup,read
INSTRUMENTATION_CODE: -1
```

On failure, `result=FAIL` comes with `failed`, which is `setup` or a stage below, and `line`. The line is in `LinkedTests.java` for `setup` and otherwise in `Scenario.java`. An unknown line is 0. No exception or reply text is reported.

## Sequence

The app sends exactly six requests, with JSON-RPC IDs 1 to 6. The host must check their order and arguments.

| Stage       | Tool                   | Requires                                                                    |
| ----------- | ---------------------- | --------------------------------------------------------------------------- |
| `links`     | `t3_environment_links` | One reachable host, `lab`.                                                  |
| `projects`  | `t3_project_list`      | One project and no further page.                                            |
| `lost`      | `t3_thread_launch`     | The host accepts `req1` but answers 503. The request is saved as uncertain. |
| `reconcile` | `t3_thread_list`       | A new client restores `req1` and finds its thread without a second launch.  |
| `followup`  | `t3_thread_send`       | `req2` reaches the same thread.                                             |
| `read`      | `t3_thread_read`       | One message, `Fixture complete`.                                            |

Each call uses one direct connection, with no proxy, redirects or retries. Connecting and each read may take 5 seconds, and a call is cut off after 10. Replies must be valid UTF-8 JSON of at most 16 KiB. Any other launch failure also fails `lost`, because only a 503 shows that the host answered.

## Limits

- A pass says nothing about real T3 authentication, MCP sessions, TLS or schema compatibility.
- The client is recreated in the same process, where Android caches preferences. This does not test process death or a reboot.
- The local session name limits which saved requests can be reconciled. It is not sent, so the host cannot check it.
- The follow-up reply names no project. The adapter checks its host and thread only.
- The adapter treats every sent launch as lost, because the fixture has no successful launch reply.
