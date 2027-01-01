# Card test fixture

Runs `TestCardRealServer`, `TestCardAskRealServer`, `TestPeerCardRealServer` and `TestQuickRealServer` from [jesusd](../../jesusd) against
the genuine T3 server. `provider.ts` stands in for Codex and answers with fixed text, so no
account, model or network is used.

You need Linux, root or unprivileged user namespaces, Bun, Go 1.25 or newer, the T3 0.1.18
binary with its neighbouring files, `ip`, and util-linux 2.39 or newer.

```sh
JESUSD_T3=/path/to/t3 FIXTURE_ROOT=/path/to/private/dir ./run.sh all
```

| Mode        | Runs                                                                            | Test limit |
| ----------- | ------------------------------------------------------------------------------- | ---------- |
| `card`      | A reply on this phone: stream, replay, attach, interrupt, and `ask`             | 200 s      |
| `ask`       | Steps, a stale answer, an approval, a refusal and questions                     | 140 s      |
| `peer`      | The same through a second T3 server, linked and then unlinked                   | 140 s      |
| `all`       | `card`, `peer` and Quick Chat classification, promotion and replay              | 340 s      |
| `slow`      | Optional. `card` with a reply that streams for over 5 minutes                   | 440 s      |
| `slow-peer` | Remote stream over five minutes with an eight-second outage and recovery        | 440 s      |
| `draft`     | Picture and app context, 99-second draft, outage, restart, replay and follow-up | 260 s      |

The draft trial reads independent receipts from the scripted provider to
check that the first question carried the picture and app label, and that
the follow-up reached the same thread exactly once. It exercises the
service. Android still needs a separate test for the card and text insertion.

`peer` links with a standard code and with one that allows less. The provider writes
the approval policy and sandbox of each thread to `access.jsonl`, which shows what a
new chat really got.

Each of the two builds may take another 180 s. The first run fills the Go cache.

| Variable       | Value                                                                                                       |
| -------------- | ----------------------------------------------------------------------------------------------------------- |
| `JESUSD_T3`    | Absolute path of T3. Required                                                                               |
| `FIXTURE_ROOT` | Absolute path outside the checkout. Created if missing, otherwise it must be yours with mode 0700. Required |
| `BUN`, `GO`    | Absolute paths. Default to the ones on `PATH`                                                               |

## Relay recovery

To include the occupied-port test, build the same guard used by the product
with the host SQLite development package (SQLite 3.38 or newer). From this
directory, choose a private absolute path outside the checkout for `out`.

```sh
export JESUSD_PEER_GUARD="$out/jesus-peer-guard"
cc -Wall -Wextra -Werror ../../peer_guard.c -lsqlite3 -o "$JESUSD_PEER_GUARD"
TMPDIR="$out" python3 -IB ../../peer_guard_test.py
JESUSD_T3=/path/to/t3 FIXTURE_ROOT="$out/fixture" ./run.sh all
```

The peer trial restarts the local server with a different listener on the
saved port. It requires a successful local reply, remote refusal, successful
disconnect and zero connections to that listener.

## Isolation

The script always enters new mount, network and PID namespaces, and stops if that fails.
Only loopback exists there. The host's files are read-only but still readable. The caller's
environment is dropped, and `HOME` is an empty directory. Builds run in the sandbox too, and
Go may not download anything.

Test data lives in a 1500 MB tmpfs and disappears with the sandbox, along with every process
in it. Only the Go build cache stays in `FIXTURE_ROOT/cache`.

The output has states, byte counts and test names, not message text, codes or tokens.
A selected test that is skipped or missing fails the run. Status 2 means a setup problem.

## Check the Android card

This is a separate integration test. Use a disposable emulator, a private T3
server with a throwaway project, and a fresh copy of
[Draft Box](https://github.com/Technet99m/JesusOS/tree/645287ee16d2e91270dac863066f1ed17b9ace68/apps/DraftBox).
The fixture has no network or send capability. Run the test server's provider
as `bun /absolute/path/to/provider.ts --draft` with the CLI arguments appended.
Keep the server, provider and emulator inside an isolated network. Use a fresh
home directory and keep all pairing codes, credentials and traces private.

1. Enable the assistant shortcut, overlays, screen context and Phone Use.
   [Link the test project](../../../../apps/JesusAssistant/README.md#link-an-agent-to-a-project)
   and grant picture access separately. Leave Android's floating accessibility
   shortcut visible. Open Draft Box with the string extra `fixture=delayed`.
2. Focus Maya Reed’s empty message field. Press Meta+Space, choose the linked
   project and ask **Draft a reply to this** with the picture. Keep the editor
   in front. Interrupt only the test server connection for 15 seconds partway
   through the reply. Look for **Reconnecting** and then ten growing paragraphs
   ending in “See you soon!” over about 100 seconds.
3. Tap **Use as draft**. Hold Power over the same editor. Remove the picture
   with the cross beside its preview. Ask **Make it shorter** and tap
   **Replace draft**. Expect two text actions. Return to the recipient list
   to save. Use Draft Box’s independent verifier to check the complete set of
   files. The only recipient must be `maya_reed` with “Thanks, Maya! Thursday works.”
4. Check both the T3 conversation and provider receipts. Expect two questions
   in one thread, both with app context, only the first with an image. Reject
   a duplicate even if the visible answer and saved draft look right.
5. In a separate trial, edit the inserted text by hand before asking again.
   Neither insertion button should appear. Read the file again after leaving
   the editor and confirm the manual edit survived.

For recovery, send `SlowStudio906` in that thread, update the test APK with
the same signer while text is arriving and reboot without wiping data. Open
the reply notification and stop the running turn. Check for an interruption
in the provider log, then continue in the original thread. The permission
to replace editor text does not survive process death. For the full duration
test, leave a loaded browser page in front and verify all 33 numbered updates
in order on the card and on the server for more than five minutes.
