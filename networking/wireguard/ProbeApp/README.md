# WireGuard application probe

This test-only APK instruments its own package on a disposable emulator. It requires a regular application UID and requests only `android.permission.INTERNET`. It sends four concurrent HTTP GETs to the local test peers. The addresses, port 8080, path `/health` and expected ASCII bodies are fixed. Each body ends in one LF.

| Result key | Address     | Body       | Normal | A outage | B outage | `denied-all` |
| ---------- | ----------- | ---------- | ------ | -------- | -------- | ------------ |
| `a4`       | `10.73.1.1` | `peer-a\n` | `OK`   | `DOWN`   | `OK`     | `DOWN`       |
| `a6`       | `fd73:1::1` | `peer-a\n` | `OK`   | `DOWN`   | `OK`     | `DOWN`       |
| `b4`       | `10.73.2.1` | `peer-b\n` | `OK`   | `OK`     | `DOWN`   | `DOWN`       |
| `b6`       | `fd73:2::1` | `peer-b\n` | `OK`   | `OK`     | `DOWN`   | `DOWN`       |

## Build and inspect offline

Set `ANDROID_HOME` to an SDK with platform 35 and build-tools 35.0.0. Choose a private directory `$out` outside the checkout for the APK, signing key and intermediate files. From the repository root run the following commands with a JDK supporting `--release 11`.

```bash
apps/Assistant/build.sh "$out" networking/wireguard/ProbeApp
networking/wireguard/ProbeApp/check.sh "$out/ProbeApp.apk"
```

`check.sh` verifies the signature and alignment, `testOnly=true`, the single Internet permission and `.Probe` targeting `org.jesusos.wgprobe`. It then runs `tests/CheckTest.java` and `tests/DnsTest.java` on the host JVM with scripted replies and no sockets. The tests check that `normal` fails on any first-round failure, even if a retry would succeed. They also cover each unexpected reply from either address family in each round of the four outage scenarios and `denied-all`. They require all four requests of a round to be in flight together. The APK allows cleartext HTTP for the local fixture. The client bypasses proxies, disables caching and redirects, and never logs response data or exceptions.

## Emulator contract

Use only on an isolated disposable emulator with the test routes in place. Install the test APK with the test-only install flag. Run the first Android shell command with both peers up, and again after each recovery. Use `silent-a` or `silent-b` while that peer drops packets with its route installed. Use `down-a` or `down-b` when the corresponding interface is removed and only the unreachable fallback applies. The probe scenario selects an expectation and never changes the network. The peer process has its own `down-a` command that stops a listener. It does not remove an interface.

```sh
am instrument -w -r org.jesusos.wgprobe/.Probe
am instrument -w -r -e scenario silent-a org.jesusos.wgprobe/.Probe
am instrument -w -r -e scenario down-a org.jesusos.wgprobe/.Probe
am instrument -w -r -e scenario down-b org.jesusos.wgprobe/.Probe
am instrument -w -r -e scenario silent-b org.jesusos.wgprobe/.Probe
```

With both grants revoked, keep both peers up. Run the check once for the owner with `user_id=0` and again with the temporary user’s Android user ID. In `denied-all`, the probe must see an immediate route rejection (`NO_ROUTE`) for all four addresses in each of three HTTP rounds and in one DNS round. A timeout also reports `DOWN` but fails the run.

```sh
am instrument --user "$user_id" -w -r -e scenario denied-all org.jesusos.wgprobe/.Probe
```

The default scenario is `normal`. It runs one round, requires all four requests to succeed and never retries, so a brief interruption fails the run. Any WireGuard handshake must complete within that round's deadlines. The outage scenarios and `denied-all` run three rounds. In each of the three outage rounds, both requests to the active peer must succeed. Both connections to the affected peer must time out in a silent outage and fail with "no route to host" after removal. Any other connection failure fails the outage check. The first round that does not match its scenario ends the run with `result=FAIL`. Each round has a 7.5-second deadline, with 4.5 seconds to connect and 2 seconds per read. Rounds are 500 ms apart. Allow 35 seconds per invocation on the host.

Require `INSTRUMENTATION_CODE: -1` and these six keys in `INSTRUMENTATION_RESULT: key=value` lines, in any order: `a4`, `a6`, `b4`, `b6`, `uid` and `result`. Check `result=PASS`, the decimal `uid` against the installed app UID, and the four statuses from the last round run against the table. `OK` requires HTTP 200 and the exact body. `DOWN` means a connection timeout or unreachable route before HTTP. An unclassified connection failure reports `OTHER_DOWN` on the affected address and fails every scenario. A redirect, bad body, read timeout or incomplete round yields `ERROR` and fails the run. Unknown scenarios and non-application UIDs fail before requests. Treat `result=FAIL` (code 0), timeout or missing output as failure even if the shell exits successfully.

Four more keys show how connections to each peer failed, counted over both address families and every round attempted. Every scenario reports all four. The host requires the expected counts even when the APK reports a pass.

| Key          | Counts                           | `silent-a` | `down-a` | `silent-b` | `down-b` | `denied-all` |
| ------------ | -------------------------------- | ---------- | -------- | ---------- | -------- | ------------ |
| `a_timeout`  | Connection timeouts to A         | 6          | 0        | 0          | 0        | 0            |
| `a_no_route` | Immediate route rejections for A | 0          | 6        | 0          | 0        | 6            |
| `b_timeout`  | Connection timeouts to B         | 0          | 0        | 6          | 0        | 0            |
| `b_no_route` | Immediate route rejections for B | 0          | 0        | 0          | 6        | 6            |

Android raises `NoRouteToHostException` only when the connect call itself fails with `EHOSTUNREACH` or `EADDRNOTAVAIL`, so the distinction needs no timing threshold. Other connection failures, such as a refusal or `ENETUNREACH`, report `OTHER_DOWN` and add to neither count. Only the last round attempted reports individual statuses. The counters also include earlier rounds.

Three more integer keys are always reported:

| Key            | Meaning                                                       | Passing value                                           |
| -------------- | ------------------------------------------------------------- | ------------------------------------------------------- |
| `rounds`       | HTTP rounds attempted, or 0 if the run failed before requests | 1 for `normal`, 3 for every outage and for `denied-all` |
| `a_other_down` | `OTHER_DOWN` HTTP outcomes for A over all attempted rounds    | 0                                                       |
| `b_other_down` | `OTHER_DOWN` HTTP outcomes for B over all attempted rounds    | 0                                                       |

## DNS evidence

The host also requires `dns_a4`, `dns_a6`, `dns_b4` and `dns_b6` to match the table. After each successful HTTP scenario, the APK queries the same four addresses directly on UDP port 53. Each peer answers only the fixed A or AAAA question for `probe.invalid`. The client checks the transaction ID and exact answer. No system resolver settings change.

Require all four DNS counters for every passing invocation. Each counts one query per address family for its peer during the single DNS round. They stay at zero if the HTTP scenario failed, because no query ran.

| Scenario                            | `dns_a_timeout` | `dns_a_no_route` | `dns_b_timeout` | `dns_b_no_route` |
| ----------------------------------- | --------------- | ---------------- | --------------- | ---------------- |
| Both peers up                       | 0               | 0                | 0               | 0                |
| A silently drops packets            | 2               | 0                | 0               | 0                |
| A has an unreachable fallback route | 0               | 2                | 0               | 0                |
| B silently drops packets            | 0               | 0                | 2               | 0                |
| B has an unreachable fallback route | 0               | 0                | 0               | 2                |
| Both grants revoked (`denied-all`)  | 0               | 2                | 0               | 2                |

A timeout requires a successful send followed by a receive timeout. An immediate rejection requires `NoRouteToHostException`, `EHOSTUNREACH` or `ENETUNREACH` before the send completes. Both address families must match the HTTP scenario. In a single-peer outage the active peer must answer both queries. DNS reports any mismatch as `ERROR`. Only HTTP uses `OTHER_DOWN`. An unexpected reply or a refusal fails every scenario.

This verifies application reachability. Use the fixture's peer counters and tunnel state to confirm which paths carried the requests.
