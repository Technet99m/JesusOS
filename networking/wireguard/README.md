# Concurrent WireGuard on Android

The components can be tested separately.

- [Policy](policy/README.md) and [profile import](profiles/README.md) handle per-profile reservations, overlapping routes, resolver ownership and independent lifecycles. The [profile store](store/README.md) uses Android Keystore and private app storage. The JVM tests and [Android runtime tests](ProfileTests/README.md) use a fake backend.
- [Live Manager](Live/README.md) runs independent wireguard-go devices behind one Android VPN service. The arm64-v8a and x86_64 test APKs need Android VPN consent and no root. See the [four-peer results](Live/README.md#jesusos-emulator-results).
- [Tunnel lab](Manager/README.md) provides an Android interface for importing synthetic profiles, confirming encrypted storage and managing independent simulated connections. The [UI tests](ManagerTests/README.md) use fresh, disposable configurations.
- [Disposable peers](peers/README.md) run two or four independent WireGuard devices on separate userspace network stacks. Their outer UDP sockets bind only to IPv4 host loopback.
- [ProbeApp](ProbeApp/README.md) sends concurrent IPv4 and IPv6 requests from an ordinary guest app UID. A separate test helper sets up the kernel interfaces in an isolated Android userdebug emulator.

The live APK is a userspace backend. Kernel integration remains separate. The [kernel and Android integration findings](CAPABILITIES.md) describe the required netd, VPN, SELinux and DNS work. The guest test exercises the kernel directly. It cannot establish platform-service authorization, DNS isolation, always-on VPN behavior, protection across Android profiles or behavior on a physical phone.

## Reproduce the kernel guest test

Use an x86_64 Linux host with Go 1.25.4 or newer and the [fixture build dependencies](../../apps/Assistant/README.md). Run these commands from the manifest checkout. Keep output in a new private directory outside Git.

```bash
umask 077
out=$(mktemp -d ../wg-probe.XXXXXXXX)
out=$(realpath "$out")
export CGO_ENABLED=0
(cd networking/wireguard/peers && go mod verify && go test ./... && go build -trimpath -o "$out/peers" .)
(cd networking/wireguard/guest && go mod verify && go test ./... && go build -trimpath -o "$out/probe" .)
apps/Assistant/build.sh "$out" networking/wireguard/ProbeApp
networking/wireguard/ProbeApp/check.sh "$out/ProbeApp.apk"
networking/wireguard/ProfileTests/build.sh "$out"
```

Add `--wireguard "$out"` to the [emulator smoke command](../../tools/emulator/README.md). Use only freshly built artifacts you trust. For example, with the SDK control image installed:

```bash
bun tools/emulator/smoke.ts --kind stock --boots 1 --wireguard "$out" \
  --image "$ANDROID_HOME/system-images/android-37.0/default/x86_64" --out "$out/evidence"
```

The stock SDK control supports the rooted bridge used for this test. LineageOS disables rooted debugging by default. Run ordinary Lineage acceptance separately with no `--wireguard` flag. The runner owns a new AVD and checks its identity before and after reboot. The extra test uses `adb root` **inside this disposable guest only** to install temporary routing rules for the test UID. Global SELinux stays enforcing. The Lineage userdebug helper can run in the permissive `su` domain. The runner records the domain. This does not test a production SELinux policy. The guest helper refuses other device types and only accepts the two generated peer configurations. Never install the helper or test APKs in a product. No host TUN device, route, resolver or firewall change is required.

1. Start distinct loopback peers with fresh in-memory keys. Pass the client configurations to the guest helper over standard input. Do not print them.
2. Give B the probe UID's default routes. Verify both of A's destinations initially select B, then reserve A's more specific subnets with unreachable routes before starting A.
3. Require successful HTTP and direct UDP DNS replies from each peer on both address families. Drop A's packets, continue probing B, remove only A's interface, then verify the kernel lookup for the probe UID is unreachable for both A destinations.
4. Restore A with a new kernel interface and handshake. Require B's original interface and handshake to survive. Verify traffic on both peers again.
5. Drop packets to B while A remains up. Check for six HTTP timeouts and two DNS timeouts on B, with fresh replies from A. Then remove B. Require six HTTP connection attempts and two DNS requests to B to report unreachable, with A still carrying traffic. Restart B and require a fresh interface and handshake while A retains its interface and session.
6. Remove the temporary setup and stop the guest. Check the per-boot `events.json` for the binary hashes, interface indices, per-phase app results, handshakes, byte counters, peer request counts and cleanup.

The initial check and each recovery require both peers to answer on the first HTTP round. Outage and removal checks require three rounds. Each reachable peer must receive exactly one HTTP request per family per round and one DNS query per family per phase. A blocked peer must receive none. These samples check the state after each change. They cannot establish continuous service between probes.

During each silent outage, compare the two `dropped_datagrams` counters in `WireGuard peer evidence` with the A and B counts at `WireGuard drop started`. Only the selected listener may count new discards. These are unauthenticated loopback datagrams and may include keepalives or unrelated local traffic. The runner separately checks application results, peer request counts and authenticated tunnel traffic.

The helper also asks the kernel which interface would carry packets from the probe UID to `192.0.2.1` and `2001:db8::1`. Both lookups must select B when present and report unreachable while B is removed. No packets are sent to these addresses. For all six destinations the helper also checks that neither the shell UID nor a neighboring app UID selects a test interface or the test routing table. These are route lookups, not traffic tests from additional users. Partial initialization and restart failures roll back acknowledged additions. If a kernel operation cannot be undone, shut down the disposable guest.

The guest app asks each inner peer directly for `probe.invalid` on UDP port 53. This tests DNS packets, responses and failure isolation on both families. Android’s default resolver and Private DNS remain unchanged. After the debug bridge returns to its normal UID, the separate profile APK tests the importer and lifecycle on Android with a simulated backend.

All activity is synthetic. Guest route lookups cover the tested destinations and UID. They do not prove that every socket binding or future platform configuration prevents leakage. Protect the entire output directory, especially after an interrupted run.

## Lineage userdebug opt-in

Run this separately on a disposable emulator after the ordinary two-boot checks.
Use the [test driver](../../apps/DebugSettingsTests/) only for this purpose. Supply
the checksum receipt from the exact build and set `ANDROID_PRODUCT_OUT` as for
the [Lineage smoke test](../../tools/emulator/README.md).

```bash
apps/Assistant/build.sh "$out" apps/DebugSettingsTests
bun tools/emulator/smoke.ts --kind lineage --provision --boots 1 \
  --checksums "$run/images.sha256" --wireguard "$out" \
  --debug-settings "$out" --out "$out/evidence"
```

The driver uses the Settings UI to enable Developer options if needed and
requires Rooted debugging to be off initially. It checks the switch again
after enabling it. The probe uses the guest debug bridge only during the
kernel test. After returning to the shell UID, the runner turns the switch
off, waits for reconnection and verifies the setting again. It leaves the
Developer options master switch alone during cleanup to preserve the bridge.
The guest must keep ADB authentication enabled. Check for the final
`Rooted debugging disabled` event and empty WireGuard cleanup errors.
Treat an interrupted run as unverified. Never reuse its writable guest disks.

## Traffic separation between Android users

Add `--wg-users` to the Lineage userdebug command above for a separate run on fresh guest disks. Keep the original owner-only test for simultaneous split and default routing. The two-user test uses two fixed split routes and skips the profile importer.

The runner installs ProbeApp in the owner and a new temporary Android user. The two instances share an app ID but have different UIDs. The runner verifies that the second user is ephemeral, for testing, unlocked and running in the background. The guest helper resolves the same two UIDs independently.

| Phase   | Owner   | Temporary user |
| ------- | ------- | -------------- |
| Initial | A only  | B only         |
| Revoked | Neither | Neither        |
| Swapped | B only  | A only         |

Both kernel interfaces stay up. Each user has unreachable fallback routes covering both peers on IPv4 and IPv6. The [guest helper](guest/) removes the first grants and checks that both users are blocked before granting the opposite routes. The test runs one app instance at a time to attribute changes in the isolated peer counters.

After setup the runner waits six seconds, covering the first five-second keepalive interval. Both peers and both interfaces must already have authenticated before the first app request. The runner checks that both peers have received zero HTTP and DNS requests at this point. A new handshake during the measured phases fails the continuity check, even if all app requests succeed.

The first two `WireGuard user traffic` events must be followed by two `WireGuard user denied` events before the last two traffic events. During revocation, the helper rechecks the kernel policy before and after each user's probe. Each app must receive six HTTP and two direct DNS route rejections per peer and zero timeouts. All eight HTTP and DNS listener counts must remain unchanged. Only then does the helper grant the opposite routes.

Each of the four traffic events requires three HTTP requests and one direct UDP DNS request per address family on the assigned peer. The other peer’s request counters must stay unchanged since the previous sample, and the app must report six HTTP and two DNS no-route errors with no timeouts. The runner also requires stable interface indices, nondecreasing byte counters and unchanged handshake timestamps after authentication. A keepalive can increase a byte counter on an otherwise idle interface.

Require an empty `WireGuard cleanup` error list, `Rooted debugging disabled` and `Temporary user removed`. The runner checks the original boot ID, shell UID and user inventory again before removing the temporary user. If identity is uncertain it stops without attempting removal. If the helper does not acknowledge setup or a routing change, the runner records an unconfirmed interface change and never races another writer against it. Discard the guest after any failure.

This exercise uses test policy on two full Android users. It leaves Android's resolver unchanged and does not cover managed work profiles, a production VPN service or arbitrary sockets.
