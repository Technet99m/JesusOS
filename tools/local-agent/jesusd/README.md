# jesusd

Runs the genuine T3 Code server on this phone and lets the assistant list, create and
open threads. It starts `/product/bin/jos/t3` and calls `/product/bin/jos/t3bridge` as
[t3bridge/README.md](../t3bridge/README.md) specifies.

## Start

Init runs `/product/bin/jos/jesusd` without arguments, as UID and GID 5901 and without
capabilities, after the first unlock. `/data/misc_ce/0/jesusos` must exist, belong to
5901 and have mode 0700. jesusd creates `t3`, `tmp` and `Projects` in it, and T3's
settings with update checks off. It keeps settings that already exist.

It starts T3 on a free loopback port, waits up to 90 seconds until a `list` succeeds,
which creates the "This phone" project, and only then listens on the abstract stream
socket `org.jesusos.t3.v1`.

Status 10–19 identifies the failing stage (identity, core limits, data directory, settings,
port, launch, readiness, socket bind, server exit, socket failure). Status 1 covers other failures.
Init restarts the service. SIGTERM stops T3 and exits 0.
Stderr gets fixed status messages, never output of T3 or user content.

T3 and running bridges get SIGKILL when jesusd dies. The kernel drops that if they enter
another SELinux domain, and it does not cover T3's own children, so init must also kill the
service's process group.

## Socket

A T3 thread connection carries one request line of at most 16 KiB and gets one line of at most
4 MiB, both counted with the newline, in the format of t3bridge. The request must arrive
within 5 seconds. Requests run one at a time, for at most about 170 seconds each.

Clients need a UID from 10000 to 19999 (`SO_PEERCRED`) and the label
`u:r:jesus_client:s0`, with or without categories (`SO_PEERSEC`). Others are disconnected
without an answer and nothing they send is read. Clients must check that the server's UID
is 5901.

`server_unavailable` means that nothing was created and a retry is safe: there are already
8 clients, the wait was longer than 30 seconds, or T3 did not answer. For `new`, the
bridge can also report it after creating the thread, so jesusd turns it into `thread_failed`.

jesusd never repeats a request, and drops one whose client left before it started. After
a `new` that ends in any other error or without an answer, `list` before trying again.

The same clients can open [T3's own web UI](web.md) in a WebView.
For the sign-in screen, `{"operation":"account","threadId":"","title":""}` returns
`{"signedIn":true}` or `{"signedIn":false}` based on the presence of a private
account file. This does not open the file, contact a server or authorize a turn.
An error leaves the account state unknown.

## Provider and phone requests

The signed client also uses this socket for [device sign-in](login.md), [a single camera question](vision.md) and [a lock screen task](phone_model.md). Each runs in a separate process. Only one provider operation runs at a time. A disconnected client cancels its operation. The login returns an optional device challenge followed by a final status. Camera input has a 480 KiB envelope and a 300 KiB JPEG limit. The phone command accepts only a task UUID. The controller checks it on every call. The model receives a bounded list of visible Settings controls, with no grant IDs or screen images.

T3 chats use a separate `phone-mcp --android --interactive` process. With Phone Use
enabled in T3 Code, `phone_apps` lists supported apps without starting a task.
`phone_start` gives the chat turn a new task and lets it move across supported
apps and ordinary Settings pages without a per-app prompt. The separate
lock-screen request still uses the restricted dark theme path.

Typed device actions have their own process, `phone-mcp --android --actions`. `device_actions`
lists them, `device_run` runs those that need no question and `device_request` asks the user
to approve one exact action, which then runs once. See
[Device actions](../../../apps/PhoneAgent/README.md#device-actions).

Ordinary phone settings have their own process, `phone-mcp --android --system`: display,
rotation, volumes, ringer, Wi-Fi and Bluetooth on or off, and the battery as read-only.
`system_get` reads one and `system_set` changes it. Both use the abstract socket
`org.jesusos.system.v1` of the signed controller, with the same peer checks as Phone
Use. They need no task, screen access or open chat, so they work with Phone Use off and
another app in front. Android limits a value to its range and reads it back. The tool
reports that value, and says so if the range limited it, if Android still works on it,
if the owner must allow it first, or if the outcome is unknown.

T3 doesn't ask before calls to these three servers. The ordinary settings never ask at
all. Phone Use and `device_request` ask on the phone itself before
[steps that need your OK](../../../apps/PhoneAgent/README.md#what-waits-for-your-ok),
and nothing that runs as UID 5901 can answer that question.

### Full access chats

New Quick Chats start in Full access, so T3 doesn't ask before a shell command or a file
change either. Codex then runs without its own sandbox. Other chats keep the mode they have,
and T3's default for new ones stays as it is.

Such a shell runs as UID 5901 in `jesus_runtime`, like the service itself:

- Android still enforces its permissions and SELinux. The shell can't tap, install an app,
  change a protected setting or answer a question of the phone.
- It can read and change everything of that UID, which includes the model sign-in, the link
  to another machine and T3's own data. It can also call T3 and the phone tools directly,
  and answer T3's own approvals, also those of chats that still ask.
- So device actions that need the user must ask in the signed controller when they run.
  A check in a tool description, in this service or in T3 is no protection.

On a linked machine a Full access chat has whatever its T3 user has there. The phone's
questions don't cover that machine.

The default T3 provider gets Android DNS and CA support through a loopback relay. Its temporary password lives in the private provider home. Processes that share the runtime UID can read it. The relay accepts TLS tunnels to the sign-in and model hosts on port 443. If it cannot start, local threads remain available.

The preflight operation checks the CLI version and verifies the two server certificates without an HTTP request or account. It also confirms that the production controller refuses an unknown task. These checks cannot prove account access.

## Build and test

    CGO_ENABLED=0 go build -trimpath -ldflags='-s -w' -o jesusd .
    go test .

`JESUSD_T3` and `JESUSD_BRIDGE` add a test against the real server. Run it in a network
namespace with only loopback. Tests leave their scratch directories in `TMPDIR`.
