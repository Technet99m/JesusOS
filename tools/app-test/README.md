# App test contract

A PC thread asks an isolated phone to test one build of a development app. The
phone returns a scoped report. After a failure, the thread fixes and rebuilds
the app and asks again under the same task.

This is an offline fixture. It has no transport, device control or T3 client,
and it has never sent a live message. The caller moves the JSON strings.

## Messages

A request has the first six fields. A report repeats them and adds three.
Unknown or missing fields are refused.

| Field                            | Value                                                                                    |
| -------------------------------- | ---------------------------------------------------------------------------------------- |
| `taskId`, `attemptId`, `buildId` | 1 to 64 lowercase letters, digits or `-`. Attempt and build IDs are unique within a task |
| `apkSha256`                      | SHA-256 of the APK, 64 lowercase hex digits                                              |
| `packageName`                    | Android package name                                                                     |
| `scenario`                       | Name of a scenario registered on the phone, never instructions                           |
| `result`                         | `pass` or `fail`                                                                         |
| `failureCode`                    | `null` for a pass, otherwise a code from the next table                                  |
| `evidenceDigests`                | Up to 8 different SHA-256 values. A pass needs at least one                              |

```json
{
  "taskId": "task-001",
  "attemptId": "attempt-001",
  "buildId": "failing",
  "apkSha256": "<64 lowercase hex>",
  "packageName": "org.jesusos.testparcel",
  "scenario": "track",
  "result": "fail",
  "failureCode": "STATUS_MISMATCH",
  "evidenceDigests": ["<64 lowercase hex>"]
}
```

| Meaning of a `fail`    | Codes                                                                                        | Next attempt                             |
| ---------------------- | -------------------------------------------------------------------------------------------- | ---------------------------------------- |
| The app failed         | `INSTALL_FAILED`, `LAUNCH_FAILED`, `CRASH`, `TIMEOUT`, `STATUS_MISMATCH`, `ASSERTION_FAILED` | Needs a new build ID and a different APK |
| The app was not judged | `ARTIFACT_MISMATCH`, `UNSUPPORTED_SCENARIO`, `INTERRUPTED`, `RUNNER_ERROR`                   | May use the same build                   |

Codes are a fixed list so that a report cannot carry log text. Add new ones to
`contract.ts` and to the phone together.

## Flow

1. `TestHost` opens its store with the environment and thread from host
   configuration. The store keeps that pin and refuses any other.
2. `host.request(caller, request)` saves an attempt. `caller` must come from
   the authenticated T3 context.
3. Deliver each string from `host.pending()` to `runner.receive()`. This does
   not run anything. It returns the saved report once there is one.
4. `runner.run(request, apk)` checks the APK's hash, runs the scenario on those
   bytes and saves the report.
5. `host.accept(report)` checks the report against its request.
6. `host.claimNotice()` returns each accepted report once, with the pinned
   thread as its destination.

A task has one open attempt at a time, keeps its package and scenario, and
closes on a pass or after 10 attempts.

## Repeats and restarts

- Both sides save their state in SQLite. Requests and reports can be delivered
  any number of times.
- The runner marks an attempt as started before acting. If it dies, the next
  start reports `INTERRUPTED` and never repeats the action.
- A repeated report returns `duplicate` and creates no notice. A different
  report for the same attempt is refused.
- A notice is marked as claimed before it is returned. If the caller dies
  before sending it, the notice is lost, not repeated. Claimed does not mean
  delivered.
- The phone only answers `receive()`, so acknowledgements cannot cause replies.
- One process can open a store at a time.

## Limits

- Reports are not signed. The transport must authenticate the phone. The host
  checks that a report fits its request, not that the test really ran.
- The runner does not read the package name from the APK. The scenario must
  check the installed package.
- The scenario must enforce its own time limit and return `TIMEOUT`.
- If a phone never reports, its attempt stays open. Start a new task.
- Digests of short values can be guessed. Hash a whole evidence file, never a
  bare pickup code.
- Anything that sends notices needs its own approval and delivery check.

## Test

```sh
bun test tools/app-test
```

The tests use synthetic bytes in place of APKs and simulate the
`org.jesusos.testparcel` scenario `track`: a failing build, then a fixed one.
Set `TMPDIR` to choose where they keep their temporary stores.

## Replay an emulator report pair

Build [Test Parcel](../../apps/TestParcel/README.md) and test the two APKs in order. Keep the array of reports private. The offline check expects task-001, attempt-001 and attempt-002, build IDs failing and fixed, package org.jesusos.testparcel and scenario track.

```sh
bun tools/app-test/parcel-replay.ts "$kit" "$reports" "$private/new.db"
```

The check derives both SHA-256 values from the APKs, accepts one failure followed by one pass, reopens the database and submits each result again. It requires one local notice per attempt for a synthetic origin. It does not send anything. Connecting the runner to an authenticated development thread, expiring grants and reconciling a crash after claiming a notice remain open.
