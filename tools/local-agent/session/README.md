# sessiond

Connects the JesusOS assistant app to a real Codex 0.180.0 app-server on the same
phone. It runs inside the Debian guest as UID 5901 and takes no arguments.

## Socket

Linux abstract stream socket `org.jesusos.assistant.session.v1`. There is no TCP
listener. The daemon closes a connection without an answer unless `SO_PEERCRED`
matches the UID in `/etc/jesusos-assistant-uid`: decimal, 10000 to 19999, optional
newline, owned by root and not writable by others. It reads the file for each
connection. The app must also check that its peer has UID 5901, because any
process can take an abstract name first.

Send one JSON line of at most 64 KiB per connection, within 5 seconds, then keep the
connection open. **Closing it, or only its output side, stops the operation.**

| Request                    | Answer                                                        |
| -------------------------- | ------------------------------------------------------------- |
| `{"op":"status"}`          | one `status` event and nothing else                           |
| `{"op":"new"}`             | `done`. The new thread replaces the saved one                 |
| `{"op":"resume"}`          | `done`. The saved thread is loaded                            |
| `{"op":"phone_status"}`    | one `delta` with a lowercase word such as `idle`, then `done` |
| `{"op":"send","text":"…"}` | `delta` events, then `done`. Text is at most 16 KiB of UTF-8  |
| `{"op":"stop"}`            | `done`, once nothing is running                               |

Events are `{"event":"status","signedIn":bool,"hasThread":bool}`,
`{"event":"delta","text":string}`, `{"event":"done"}` and
`{"event":"error","code":string}`. The last event is always `status`, `done` or
`error`; deltas may precede an error.

| Code         | Meaning                                                                 |
| ------------ | ----------------------------------------------------------------------- |
| `offline`    | The model cannot be reached. Reported after about 10 seconds of retries |
| `signed_out` | No account in this profile, or the provider refused it                  |
| `no_thread`  | Nothing is saved, or Codex cannot read it. Use `new`                    |
| `busy`       | Another operation is running, or there are 8 connections                |
| `tool`       | The phone tool failed, or Codex tried something not allowed             |
| `stopped`    | Stop, a disconnect, or an interrupted turn                              |
| `failed`     | Anything else, including an invalid request                             |

`send` checks the sign-in before the thread. `status` and `stop` work during other
operations. `stop` ends the model turn; the Stop control in Android remains the way
to end a phone action that has already begun.

## State

`/home/agent/assistant` holds the thread ID (`thread`) and Codex's private home
(`.codex`), where Codex also keeps conversations. `config.toml` is rewritten before
every launch. The daemon refuses to start Codex if plugins, skills, hooks, rules or
`AGENTS.md` files have been added. A sign-in is only read: when `auth.json` changes,
the next idle request starts a new app-server, which can take about 5 seconds.

## Limits on the model

The only MCP server is `/usr/local/bin/phone-mcp` with `phone_status`,
`phone_observe` and `phone_act`. Codex runs them without asking, so Android must
approve the task and check every action. Shell, web search, plugins, apps, hooks and
sub-agents are off, the sandbox is read-only and approval requests are refused. The
daemon confirms the main settings with `config/read` at each launch and ends a turn
that shows any other kind of action.

Codex still names a few tools to the model that cannot do anything here. `exec`
needs the code-mode host, which is off, and `apply_patch` is refused.

## Build and test

```sh
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -trimpath -ldflags='-s -w' -o sessiond .
SESSION_TEST_CODEX=/path/to/codex unshare -n sh -c 'ip link set lo up && go test .'
```

Tests need root. The model in them is a script on loopback with a made-up key.
