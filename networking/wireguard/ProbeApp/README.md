# WireGuard application probe

This test-only APK instruments its own package on a disposable emulator. It requires a regular application UID and requests only `android.permission.INTERNET`. It sends four concurrent HTTP GETs to the local test peers. The addresses, port 8080, path `/health` and expected ASCII bodies are fixed. Each body ends in one LF.

| Result key | Address     | Body       | Normal | A down | B down | B silent |
| ---------- | ----------- | ---------- | ------ | ------ | ------ | -------- |
| `a4`       | `10.73.1.1` | `peer-a\n` | `OK`   | `DOWN` | `OK`   | `OK`     |
| `a6`       | `fd73:1::1` | `peer-a\n` | `OK`   | `DOWN` | `OK`   | `OK`     |
| `b4`       | `10.73.2.1` | `peer-b\n` | `OK`   | `OK`   | `DOWN` | `DOWN`   |
| `b6`       | `fd73:2::1` | `peer-b\n` | `OK`   | `OK`   | `DOWN` | `DOWN`   |

## Build and inspect offline

Set `ANDROID_HOME` to an SDK with platform 35 and build-tools 35.0.0. Choose a private directory `$out` outside the checkout for the APK, signing key and intermediate files. From the repository root run the following commands with a JDK supporting `--release 11`.

```bash
apps/Assistant/build.sh "$out" networking/wireguard/ProbeApp
networking/wireguard/ProbeApp/check.sh "$out/ProbeApp.apk"
```

`check.sh` verifies the signature and alignment, `testOnly=true`, the single Internet permission and `.Probe` targeting `org.jesusos.wgprobe`. It then runs `tests/CheckTest.java` and `tests/DnsTest.java` on the host JVM with scripted replies and no sockets. The tests cover a B failure in each round of an A outage, and every unexpected reply from each address in each round of both B outage scenarios. They require all four requests of a round to be in flight together. The APK allows cleartext HTTP for the local fixture. The client bypasses proxies, disables caching and redirects, and never logs response data or exceptions.

## Emulator contract

Use only on an isolated disposable emulator with the test routes in place. Install the test APK with the test-only install flag. Run the first Android shell command with both peers up, and again after each recovery. Run the second while A is down. Run the third while B has only its unreachable fallback route. Run the fourth while B silently drops packets with its route still installed. The scenario selects an expectation and never changes the network.

```sh
am instrument -w -r org.jesusos.wgprobe/.Probe
am instrument -w -r -e scenario down-a org.jesusos.wgprobe/.Probe
am instrument -w -r -e scenario down-b org.jesusos.wgprobe/.Probe
am instrument -w -r -e scenario silent-b org.jesusos.wgprobe/.Probe
```

The default scenario is `normal`. It requires four successes in one round. Up to three rounds allow time for WireGuard handshakes. In `down-a`, both A connections must fail and both B requests must succeed in each of three rounds. In `down-b`, both A requests must succeed and both B connections must fail with "no route to host" in each of three rounds. A timeout or any other B failure fails `down-b`. In `silent-b`, both A requests must succeed and both B connections must time out in each of three rounds. The first round that breaks an outage rule ends the run with `result=FAIL`. Each round has a 7.5-second deadline, with 4.5 seconds to connect and 2 seconds per read. Rounds are 500 ms apart. Allow 35 seconds per invocation on the host.

Require `INSTRUMENTATION_CODE: -1` and these six keys in `INSTRUMENTATION_RESULT: key=value` lines, in any order: `a4`, `a6`, `b4`, `b6`, `uid` and `result`. Check `result=PASS`, the decimal `uid` against the installed app UID, and the four statuses from the last round run against the table. `OK` requires HTTP 200 and the exact body. `DOWN` means a connection timeout, connection failure or unreachable route before HTTP. A redirect, bad body, read timeout or incomplete round yields `ERROR` and fails the run. Unknown scenarios and non-application UIDs fail before requests. Treat `result=FAIL` (code 0), timeout or missing output as failure even if the shell exits successfully.

Four more keys show how connections to each peer failed, counted over both address families and every round run, including retries. Every scenario reports all four. The host requires the expected counts even when the APK reports a pass.

| Key          | Counts                                     | Passing `down-a`                                                              | Passing `down-b` | Passing `silent-b` |
| ------------ | ------------------------------------------ | ----------------------------------------------------------------------------- | ---------------- | ------------------ |
| `a_timeout`  | Connection timeouts to A                   | `6` while the peer drops packets                                              | `0`              | `0`                |
| `a_no_route` | Immediate "no route to host" failures to A | `6` after A's interface is removed and the unreachable fallback route applies | `0`              | `0`                |
| `b_timeout`  | Connection timeouts to B                   | `0`                                                                           | `0`              | `6`                |
| `b_no_route` | Immediate "no route to host" failures to B | `0`                                                                           | `6`              | `0`                |

Android raises `NoRouteToHostException` only when the connect call itself fails with `EHOSTUNREACH` or `EADDRNOTAVAIL`, so the distinction needs no timing threshold. Other connection failures, such as a refusal or `ENETUNREACH`, still report `DOWN` but add to neither count. In `normal`, `a_timeout` and `b_timeout` may each be above zero while handshakes complete.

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

A timeout requires a successful send followed by a receive timeout. An immediate rejection requires `NoRouteToHostException`, `EHOSTUNREACH` or `ENETUNREACH` before the send completes. In `down-a`, mixed outcomes across A’s address families or either B query failing fail the probe. Both B outage scenarios require both A queries to succeed. Both B queries must time out in `silent-b` and receive immediate rejections in `down-b`. An unexpected reply or a refusal fails every scenario.

This verifies application reachability. Use the fixture's peer counters and tunnel state to confirm which paths carried the requests.
