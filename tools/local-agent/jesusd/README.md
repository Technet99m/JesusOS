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
Stderr gets one fixed line, never output of T3 or user content.

T3 and running bridges get SIGKILL when jesusd dies. The kernel drops that if they enter
another SELinux domain, and it does not cover T3's own children, so init must also kill the
service's process group.

## Socket

Each connection carries one request line of at most 16 KiB and gets one line of at most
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

## Build and test

    CGO_ENABLED=0 go build -trimpath -ldflags='-s -w' -o jesusd .
    go test .

`JESUSD_T3` and `JESUSD_BRIDGE` add a test against the real server. Run it in a network
namespace with only loopback. Tests leave their scratch directories in `TMPDIR`.
