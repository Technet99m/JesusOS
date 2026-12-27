# Card test fixture

Runs `TestCardRealServer` and `TestPeerCardRealServer` from [jesusd](../../jesusd) against
the genuine T3 server. `provider.ts` stands in for Codex and answers with fixed text, so no
account, model or network is used.

You need Linux, root or unprivileged user namespaces, Bun, Go 1.25 or newer, the T3 0.1.18
binary with its neighbouring files, `ip`, and util-linux 2.39 or newer.

```sh
JESUSD_T3=/path/to/t3 FIXTURE_ROOT=/path/to/private/dir ./run.sh all
```

| Mode        | Runs                                                                            | Test limit |
| ----------- | ------------------------------------------------------------------------------- | ---------- |
| `card`      | A reply on this phone: stream, replay, attach, interrupt                        | 140 s      |
| `peer`      | The same through a second T3 server, linked and then unlinked                   | 140 s      |
| `all`       | Both                                                                            | 280 s      |
| `slow`      | Optional. `card` with a reply that streams for over 5 minutes                   | 440 s      |
| `slow-peer` | Remote stream over five minutes with an eight-second outage and recovery        | 440 s      |
| `draft`     | Picture and app context, 99-second draft, outage, restart, replay and follow-up | 260 s      |

The draft trial reads independent receipts from the scripted provider to
check that the first question carried the picture and app label, and that
the follow-up reached the same thread exactly once. It exercises the
service. Android still needs a separate test for the card and text insertion.

Each of the two builds may take another 180 s. The first run fills the Go cache.

| Variable       | Value                                                                                                       |
| -------------- | ----------------------------------------------------------------------------------------------------------- |
| `JESUSD_T3`    | Absolute path of T3. Required                                                                               |
| `FIXTURE_ROOT` | Absolute path outside the checkout. Created if missing, otherwise it must be yours with mode 0700. Required |
| `BUN`, `GO`    | Absolute paths. Default to the ones on `PATH`                                                               |

## Isolation

The script always enters new mount, network and PID namespaces, and stops if that fails.
Only loopback exists there. The host's files are read-only but still readable. The caller's
environment is dropped, and `HOME` is an empty directory. Builds run in the sandbox too, and
Go may not download anything.

Test data lives in a 1500 MB tmpfs and disappears with the sandbox, along with every process
in it. Only the Go build cache stays in `FIXTURE_ROOT/cache`.

The output has states, byte counts and test names, not message text, codes or tokens.
A selected test that is skipped or missing fails the run. Status 2 means a setup problem.
