# Per-profile tunnel policy

`TunnelPolicy` is the Java routing and lifecycle model for one authorized Android profile. It accepts only an ID, canonical network prefixes and numeric DNS servers. It does no name resolution, key handling, packet transport or operating-system configuration.

## Backend contract

1. Create one policy per authorized profile. Give each independent WireGuard instance a stable ID. Call `start(config)` before opening it. A rejected configuration leaves existing tunnels untouched.
2. Apply `capture()` atomically. Its `reserved` list includes unavailable tunnels. Its `prefixes` are the routes to intercept, which can include addresses that no tunnel can carry. Keep those routes captured during reconnection.
3. Keep the returned `Attempt` with its backend instance. Call `online(attempt)` when ready. `route(address)` selects the longest prefix. Only `FORWARD` carries an attempt. Discard `DROP` packets. `BYPASS` applies outside the captured ranges. For incoming packets, verify the peer and require `accepts(attempt, source)` before delivery. A default tunnel cannot deliver a packet with a source reserved by a more-specific tunnel. Serialize final dispatch with backend teardown to avoid acting on stale decisions.
4. Call `record(attempt, txDelta, rxDelta)` with nonnegative successful byte deltas. A transient `fail(attempt)` keeps counters, routes and resolver ownership. `retry(id)` replaces the attempt and keeps dropping until the new instance is online. Late callbacks cannot change a restarted tunnel.
5. Use `block(id)` for a user stop that keeps the reservation. `restart(id)` replaces an up, connecting or blocked attempt without releasing routes, resolver ownership or counters. Stop the previous device before launching its replacement. A failed or blocked tunnel retains its prefixes against new, narrower claims until a replacement is online. Existing more-specific reservations stay in force. Use `stop(id)` only to release the reservation and counters, allowing fallback to a broader tunnel or the underlying network.
6. On profile revocation, call `revoke()` and tear down every backend instance. Stale decisions must be discarded. The revoked policy rejects starts and returns `DROP` for all subsequent lookups. A new grant requires a new policy.

## Defaults and DNS

One tunnel may claim a default for either or both address families, including an equivalent set of split prefixes. A second default owner or identical route is rejected. Full coverage of either family captures both `0.0.0.0/0` and `::/0`, even when several split tunnels cover that family together. For example, with an IPv4 default and an IPv6 split route, IPv6 outside that split is dropped.

Until per-domain selection exists, only one reserved tunnel can specify DNS servers. A more-specific route may coexist with a broader one only if every resolver address still belongs to its declaring tunnel. The backend must enforce `capture().dnsMode` or reject the plan.

| Mode     | When                                                     | Resolver behavior                                                            |
| -------- | -------------------------------------------------------- | ---------------------------------------------------------------------------- |
| `TUNNEL` | One DNS owner                                            | Use only `dnsOwner.resolvers`. No fallback if the owner fails or is blocked. |
| `BLOCK`  | Default without configured DNS                           | Block system DNS to avoid using a resolver outside the profile's policy.     |
| `SYSTEM` | Split routes only, or no tunnels, with no configured DNS | Leave the system resolver in place. Queries may leave the VPN.               |

These modes govern the system resolver. They cannot classify encrypted DNS inside application traffic.

## Host checks

From this directory, choose a private classes directory outside the checkout and use JDK 11 or later.

```sh
javac --release 11 -Xlint:all -Werror -d "$classes" \
    src/org/jesusos/wireguard/*.java tests/org/jesusos/wireguard/*.java
java -cp "$classes" org.jesusos.wireguard.TunnelPolicyTest
```

These checks exercise the in-memory policy. Actual handshake, traffic isolation and DNS behavior require separate guest tests.
