# Disposable WireGuard peers

This Linux host fixture defaults to two simultaneous Android tunnels.
Use `-count 4` for the [live Android trial](../Live/README.md). C and D use
subnets 3 and 4, the same address pattern as A and B, and identical control
commands with `-c` and `-d` suffixes. The optional `wrong_destination` counter
checks decrypted packets addressed to another fixture server before delivery. Each peer runs
wireguard-go and its own userspace TCP/IP stack. Only the outer UDP sockets
bind to the host, on separate ephemeral ports at `127.0.0.1`. The health
servers listen inside their respective tunnels. The fixture needs no root,
kernel TUN interface, network namespace, route, DNS or firewall changes.

## Verify on the host

From this directory with Go 1.23.1 or newer, run the following checks.

```sh
go mod verify
CGO_ENABLED=0 go vet ./...
CGO_ENABLED=0 go test -v -count=1 -timeout=60s ./...
```

The tests start two real userspace clients and peers with disposable keys. They
exercise IPv4 and IPv6 concurrently, then drop packets and restart peer A while
checking B's handshake and health counters. The tests use host loopback in
place of the emulator alias. They cover the peers independently of Android's
VPN service and route selection. To run the race detector, use a local C
compiler with `CGO_ENABLED=1 go test -race -count=1 -timeout=60s ./...`.

## Start an emulator fixture

Set `private` to an existing private directory outside Git. Run the binary
directly so signals reach it. The following example runs for at most 15 minutes.

```sh
private=/absolute/path/to/private
umask 077
run=$(mktemp -d "$private/wg.XXXXXXXX")
CGO_ENABLED=0 go build -o "$run/peers" .
"$run/peers" -dir "$run/session" -shared-address -timeout 15m &
pid=$!
```

Wait until `$run/session/status.json` shows `running: true`. The program
creates a new directory with mode 0700 and two mode-0600 profiles named
`client-a.conf` and `client-b.conf`. Give the profiles to the disposable
emulator test directly. Keep profile contents out of logs, shell arguments,
reports and Git. Each endpoint is the emulator's host alias `10.0.2.2` with
the corresponding UDP port. The profiles set no DNS or default route.

| Peer | Allowed prefixes              | IPv4 health URL                | IPv6 health URL                  | Expected body         |
| ---- | ----------------------------- | ------------------------------ | -------------------------------- | --------------------- |
| A    | `10.73.1.0/24`, `fd73:1::/64` | `http://10.73.1.1:8080/health` | `http://[fd73:1::1]:8080/health` | `peer-a` plus newline |
| B    | `10.73.2.0/24`, `fd73:2::/64` | `http://10.73.2.1:8080/health` | `http://[fd73:2::1]:8080/health` | `peer-b` plus newline |

With `-shared-address`, both client profiles use `10.73.0.2/32` and
`fd73::2/128` so one Android VPN can use the same source address for both
tunnels. The keys remain independent. Without this flag the client addresses
are `10.73.1.2/32`, `fd73:1::2/128` for A and `10.73.2.2/32`,
`fd73:2::2/128` for B. Each peer allows only its own client's exact addresses.

## Check isolation and recovery

Issue GET requests from the emulator over both tunnels. Once per second the
program replaces `status.json` with a UTC timestamp, run flags and separate
`a` and `b` records. Check `last_handshake_unix` (seconds, zero until a
handshake), `rx_bytes`, `tx_bytes`, `requests_v4` and `requests_v6`. Request
counters distinguish health checks from keepalives.

`dropped_datagrams` counts inbound loopback UDP datagrams that the peer's
listener received and discarded while in `dropped`. It is cumulative for the
run and survives `up`, `down` and socket reopens. The datagrams are raw and
unauthenticated. Keepalives, handshake retries and any other local UDP traffic
to that port all count. The counter alone cannot attribute a datagram to the
emulator or a particular health check. Discarded
outgoing packets and traffic sent while the socket is closed are not counted.

Use one command at a time. For example, atomically drop traffic on A.

```sh
printf '%s\n' drop-a > "$run/session/control.next"
mv "$run/session/control.next" "$run/session/control"
```

Wait for the matching state in `status.json` before each next step.

1. `drop-a` leaves A's socket open and discards incoming and outgoing packets.
   With A in `dropped`, require a bounded A timeout and fresh B responses over
   both address families. Verify only B's health counters advance.
2. `up-a` restores traffic. Require fresh responses from both peers.
3. `down-a` stops A and closes its UDP socket. Verify B again. Use `up-a` to
   reopen A on the original port. Restart only client A to initiate a fresh
   handshake immediately. B should keep its session during this short test.
4. Use `stop` with the same file protocol or send `kill -TERM "$pid"`, then
   `wait "$pid"`. The timeout, SIGINT and SIGTERM also stop the fixture.

Commands ending in `-b` act on B. Normal exit removes both client files and
retains the final status with `running: false`. The reported ports then refer
to the completed test. Discard any guest copies. After a forced kill, remove
any remaining private profiles individually before sharing evidence.
