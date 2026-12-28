# WireGuard guest helper

This helper runs as root inside a disposable, rooted userdebug emulator. The [WireGuard test documentation](../README.md) covers the full run. This page describes the phases of the two-user test.

Each phase runs in a separate process. The runner supplies the temporary Android user number as an argument and the two synthetic configurations on standard input. The helper verifies the required state before changing routes.

| Phase           | Required state           | Result                        | Output                  |
| --------------- | ------------------------ | ----------------------------- | ----------------------- |
| `users-init`    | No test links or routing | Owner on A, other on B        | `ready owner=… other=…` |
| `users-stats`   | Initial                  | Unchanged                     | JSON counters           |
| `users-revoke`  | Initial                  | Neither user has a peer route | None                    |
| `users-denied`  | Denied                   | Unchanged                     | JSON counters           |
| `users-grant`   | Denied                   | Owner on B, other on A        | None                    |
| `users-swapped` | Swapped                  | Unchanged                     | JSON counters           |
| `users-cleanup` | Any verified state       | No test links or routing      | None                    |

Except for setup and cleanup, every phase requires both links with the expected type, keys and split AllowedIPs. It then checks all test rules and routes, and asks the kernel for the route from each app UID to each peer address. It also confirms that unrelated UIDs do not use a test link or table. No phase relies on the result of an earlier process.

The three counter phases return the same fields. `users-denied` also requires a completed handshake on both links, so a denial is not confused with a tunnel that never connected. A recorded handshake does not prove that the session is still current. Compare interface indices, handshake times and peer request counters across samples to check continuity.

## Failures

- An error before the first routing change leaves the state unchanged.
- If a routing change fails, the helper attempts to revoke all grants. It never restores the old assignment.
- If the helper cannot confirm denial, it tries to remove both verified links and reports any failure to do so. The unreachable guards stay until `users-cleanup`. If recovery also fails, treat access as unknown and discard the disposable guest.
- A repeated `users-revoke` or `users-grant` fails. After a lost reply, do not assume which state is active.
- `users-cleanup` accepts the initial, denied, swapped and partial states. It checks every test resource before removing any, removes the links before the guards, and can be repeated.
