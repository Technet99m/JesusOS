# t3bridge

Lists, creates and opens threads in the genuine T3 Code 0.1.18 server on this phone.
The assistant runs it once per request, under the same private UID as the server. It
never sends a prompt, starts a run or signs in to a provider.

## Server launch

    $T3_BIN serve --mode web --host 127.0.0.1 --port $T3_PORT --base-dir $T3_BASE_DIR --no-browser --bootstrap-fd 0

Right after starting it, write this as one line to its stdin, then close stdin. T3 waits
one second for it.

    {"mode":"desktop","noBrowser":true,"port":T3_PORT,"host":"127.0.0.1","desktopBootstrapToken":"A","desktopBootstrapSecret":"A","desktopReadinessSecret":"S","tailscaleServeEnabled":false,"tailscaleServePort":443}

`A` and `S` are different random values of 32 bytes in lowercase hex, new for every start.
Forget `A`. Keep `S` in memory and never log either one. T3 requires `mode` and
`desktopBootstrapToken` here; `--mode web` overrides the mode, and `desktopBootstrapSecret`
stops the token from becoming a login. Send the server's stdout and stderr to /dev/null,
because `serve` prints pairing details.

## Bridge launch

No arguments. Environment:

| Variable                         | Value                                                                                      |
| -------------------------------- | ------------------------------------------------------------------------------------------ |
| `T3_BIN`                         | absolute path of the `t3` binary                                                           |
| `T3_BASE_DIR`, `HOME`, `T3_WORK` | three different existing directories, owned by this UID, not links, not writable by others |
| `TMPDIR`                         | optional, the same rules; defaults to `HOME`                                               |
| `T3_PORT`                        | the server's port, 1024 to 65535                                                           |
| `T3_READINESS_SECRET`            | `S`                                                                                        |

If `T3_BIN` is exactly `/product/bin/jos/t3`, the `t3` commands that the bridge runs get
`LD_LIBRARY_PATH=/product/bin/jos`. They inherit nothing else.

Write one JSON object of at most 16 KiB to stdin and close it:

    {"operation":"list"|"new"|"open","threadId":"...","title":"..."}

`threadId` matters only for `open` and `title` only for `new` (at most 200 characters; empty
means "New thread"). Success is exit 0 and one line:

    {"project":"This phone","threads":[{"id":"...","title":"..."}],"selected":"...","messages":[{"role":"user"|"assistant","text":"..."}]}

`project` is the title. `list` has no `selected` or `messages`. Threads are newest first,
at most 200. Messages are the newest 200 within 512 KiB of text; one longer than 64 KiB is
cut and ends in "…". JSON escaping can make the line longer than the text. Message text is
untrusted and not filtered.

Failure is exit 1 and `{"error":"CODE"}`. Nothing is written to stderr.

| Code                        | Meaning                                                          |
| --------------------------- | ---------------------------------------------------------------- |
| `bad_request`, `bad_config` | input or environment refused                                     |
| `server_unavailable`        | not listening or still starting; retry                           |
| `server_untrusted`          | not the server that holds `S`, or not 0.1.18                     |
| `auth_failed`               | the `t3` command could not issue a session                       |
| `project_failed`            | the project is archived or could not be created                  |
| `thread_not_found`          | no such thread in this project                                   |
| `thread_failed`             | T3 refused or did not confirm; after `new`, list before retrying |
| `timeout`, `internal`       | over 120 seconds or stopped by a signal; unexpected              |

## Trust

Every connection starts with a random challenge that the server must answer with
HMAC-SHA256 under `S`. Credentials follow only on that same connection, so another app on
the port sees one challenge. This needs neither `/proc` nor `pidfd_getfd`. It does not
protect against code that runs under the same UID.

The bridge logs in with `t3 auth session issue`, limited to reading and operating
orchestration for five minutes, and revokes the session before it exits.

New threads use the project's default model, or else Codex with T3's own default, and
the `approval-required` mode. The model is only recorded.

## Build and test

    CGO_ENABLED=0 go build -trimpath -ldflags='-s -w' -o t3bridge .
    go test .

`T3BRIDGE_T3` and `T3BRIDGE_BIN` add tests against the real server. Run those in a network
namespace with only loopback, with a private `HOME` and `TMPDIR`. They leave their scratch
directories in `TMPDIR`.
