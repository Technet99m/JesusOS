# Tunnel profiles and lifecycle

This Java 11 library imports WireGuard configurations and manages independent tunnel lifecycles on one Android profile. Import uses the Java Cryptography Architecture (JCA) to derive the interface's public identity for duplicate checks. Routing decisions come from [`TunnelPolicy`](../policy/README.md). A platform backend must provide packet transport, storage and Android integration.

Two files make two tunnels, each with its own private key, device, socket, status and counters. One file with several `[Peer]` sections makes one tunnel with several peers, which start, fail and stop together.

## Import

`TunnelProfile.parse(id, text)` accepts this subset of the wg-quick format. Section and setting names are case-insensitive.

| Section                    | Required                              | Optional                              |
| -------------------------- | ------------------------------------- | ------------------------------------- |
| `[Interface]`, exactly one | `PrivateKey`, `Address`               | `DNS`, `MTU`, `ListenPort`            |
| `[Peer]`, one or more      | `PublicKey`, `AllowedIPs`, `Endpoint` | `PresharedKey`, `PersistentKeepalive` |

- Each file can contain up to 65,536 characters, 32 interface addresses, 8 DNS servers, 32 peers and 256 allowed IPs across all peers.
- `Address`, `DNS` and `AllowedIPs` take comma-separated or repeated entries. Any other repeated setting is an error.
- Addresses, DNS servers and endpoints must be numeric IPv4 or IPv6. Endpoints and DNS servers cannot use loopback or link-local addresses. Hostnames and DNS search domains are rejected and never resolved.
- Every DNS server must fall inside the file's own `AllowedIPs`. Allowed IPs must have no host bits set and may not repeat across peers.
- Keys must be canonical base64 for 32 nonzero bytes. The parser checks the interface identity locally. A successful handshake is still needed to confirm the remote peer.
- `PreUp`, `PostUp`, `PreDown` and `PostDown` are rejected, as are `Table`, `FwMark`, `SaveConfig` and anything unknown.

Import requires Android API 33 or later for XDH [KeyFactory](https://developer.android.com/reference/java/security/KeyFactory) and [KeyAgreement](https://developer.android.com/reference/javax/crypto/KeyAgreement). The provider derives the interface’s public identity once using [X25519](https://www.rfc-editor.org/rfc/rfc7748.html#section-6.1). Import fails if the provider cannot verify that identity. The controller compares these public identities to reject reuse across saved tunnels.

These rules are stricter than wg-quick, so some working files need editing first. In particular, a peer without an endpoint is rejected.

`ProfileException` contains a fixed reason and line number, never file content, so it is safe to display. The imported text and parsed keys remain in the Java heap until garbage collection. Do not log or persist the text. Use the [Android profile store](../store/README.md) for credential-protected storage.

## Lifecycle

Create one `TunnelController` per profile authorization, then `add` the parsed profiles. New profiles start disabled.

| Call          | Effect                                                                                                      |
| ------------- | ----------------------------------------------------------------------------------------------------------- |
| `enable(id)`  | Reserve and capture the routes, then start the device. Conflicts are rejected before the backend is called. |
| `retry(id)`   | Start a fresh device after a failure. Routes stay reserved.                                                 |
| `block(id)`   | Stop the device and keep dropping its traffic.                                                              |
| `restart(id)` | Replace an up, connecting or blocked device without releasing routes, DNS ownership or counters.            |
| `disable(id)` | Stop the device, then release the routes. Traffic may then use a broader tunnel or the underlying network.  |
| `revoke()`    | Stop every device after Android withdraws authorization. Repeat while it returns false.                     |

`enable`, `restart` and `retry` can return before the tunnel is ready. Poll `status(id)`. If the backend cannot start a device, the state is `FAILED` and the routes stay reserved. Use `retry` to try again. If stopping or releasing fails, the tunnel stays `BLOCKED`. You can repeat `disable` to release the routes or call `restart` to retain them. A restart retries any unfinished device stop before it starts a replacement.

Besides the policy's route and DNS conflicts, the controller rejects an interface identity already used by another saved tunnel and a fixed `ListenPort` already used by an enabled one. Two tunnels may use the same interface address.

## Backend contract

A platform backend implements [`TunnelBackend`](src/org/jesusos/wireguard/TunnelBackend.java). The interface comments define the full contract.

- `capture` applies the plan's effective prefixes and [DNS mode](../policy/README.md#defaults-and-dns) atomically, or throws and leaves the old set in force. A default in either family requires intercepting both families.
- `start` creates one separate device per attempt and configures all of that profile's peers on it. Encrypted packets to peer endpoints must bypass capture.
- Each report carries the `Attempt` passed to `start`. The controller ignores reports from earlier attempts.
- Calls arrive while the controller holds its lock. They must not wait for a thread that is delivering a report.
- Route each packet with `controller.route` and deliver it only to the returned attempt's device. Discard the decision if that device has since stopped.
- After peer verification, deliver a decrypted packet to apps only if `controller.accepts(attempt, source)` confirms that this attempt still owns the source.

## Check

Use JDK 11 or later and a private scratch directory outside the checkout.

```sh
networking/wireguard/profiles/check.sh "$scratch"
```

The tests generate X25519 keys in memory and use a fake backend. They cover import, conflicts, independent restarts, stale reports, fail-closed errors and secret-free messages. They do not show that packets flow. Handshakes, leak protection and DNS need a real backend on the emulator.
