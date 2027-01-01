# WireGuard lab for JesusOS

The **Live** test app targets Android 13+ on x86_64 emulators and arm64-v8a devices. It uses the same package name as the [offline Manager](../Manager/README.md). Choose one per guest. The build produces a single-ABI APK for private installation or product staging. ARM64 hardware validation is pending.

![Main screen, a tunnel, a blocked tunnel and adding one](screenshots/dashboard.webp)

## Import a tunnel

Use a disposable [supported configuration](../profiles/README.md#import) with numeric endpoints. Open **WireGuard**. The main screen shows traffic for all tunnels, then one frame per saved tunnel. Under **Add a tunnel**, choose one of the following.

- **File** uses Android's document picker. Select a UTF-8 `.conf` file up to 64 KiB. Generic MIME types are accepted. The parser checks the contents.
- **Scan QR** offers **Use camera** or **Choose image**. Only the camera requests permission. Choose an image up to 8 MiB with a single complete QR code containing the configuration. Both paths decode locally. An emulator without a camera can use the image picker.
- **Paste** opens a masked field. Paste the configuration and choose **Continue**.

Give the tunnel a name, check its peer and route counts, then choose **Save** or **Discard**. A tunnel without a name is called by its number, such as `tunnel 2`. Names are limited to 32 characters and cannot repeat. They stay in the app's credential-protected storage, next to the encrypted configuration but not inside it. Saving leaves the new tunnel off. Leaving clears a pending review. The app creates no temporary plaintext file and does not request a persistent picker grant. Original files and images remain with their provider. The picker may show thumbnails, so treat QR images as keys.

Settings can open `org.jesusos.wgmanager/.LiveActivity` with `android.intent.action.MAIN`, `org.jesusos.wgmanager.action.IMPORT_FILE` or `org.jesusos.wgmanager.action.IMPORT_QR`. Start it from the calling activity in the same task so Back and the toolbar arrow return to the caller. Opened from the launcher, the main screen has no arrow. Only the action selects a screen. No configuration, URI or approval is read from the launch intent.

## Manage tunnels

Tap a tunnel's `[ ]` switch, approve Android's VPN prompt and tap it again. The service continues when the activity closes. VPN consent affects the whole Android profile, so use a guest without another VPN or any personal accounts.

- The switch starts or stops a tunnel. Tap the rest of its frame for its own graph, its details and **Restart**, **Rename** and **Delete**. Switch a tunnel off before deleting it.
- The graph shows the last 21 seconds, one column of squares per second, scaled to the busiest second shown. The scale never goes below 10 KB/s. A dim square is a second without traffic. A blank column is a second nobody measured. The app samples counters only while it is on screen and keeps the graph in memory, so leaving it makes a gap.
- A pink frame needs attention. **blocked** keeps the tunnel's routes reserved until you restart it or switch it off. Values that cannot be read are shown as **unavailable** and never as zero.
- Each entry owns its keys, UDP sockets and wireguard-go device. A profile can have several peers. Status shows the most recent handshake across those peers and sampled WireGuard byte counts including protocol overhead. A handshake time describes past activity. It cannot establish current reachability.
- **Restart** replaces only that device, carrying sampled totals forward and retaining its routes. A failed start after capture keeps traffic reserved for a retry. Switching a tunnel off explicitly releases the routes and resets the counters. Traffic may then use the default tunnel or underlying network. Delete a tunnel that is off to remove its stored key.
- One Android TUN captures the [policy](../policy/README.md) routes. Each device exchanges packets with the service through a private nonblocking Unix `SOCK_SEQPACKET` pair. It preserves packet boundaries and reports a hangup when the native device closes, even on an idle tunnel. A full send queue drops the packet and leaves the tunnel running. The service protects both outer sockets before applying peer settings. It checks the current attempt and longest prefix for outbound destinations and decrypted sources. A silent peer remains the owner of its routes. Other tunnels never become retry targets.
- A device channel reporting `POLLERR`, `POLLHUP` or `POLLNVAL` becomes **Blocked** even if data is also readable. Its routes remain reserved until **Restart** restores the device or the switch releases them. An error on the shared TUN pauses forwarding for all devices. The service waits 100 ms between attempts and leaves reservations intact.
- Apps see stable TUN addresses `192.0.2.254` and `fd73:ffff::2`. The service maps these to one configured client address per family, updating checksums in each direction. Those synthetic addresses are unavailable as destinations. Use numeric endpoints. The lab uses MTU 1280 and rejects smaller configured values. It handles unfragmented TCP, UDP and ICMP echo. It drops IP options, fragments, IPv6 extension headers, ICMP errors and other unsupported protocols.
- A single DNS owner supplies Android's VPN resolvers. Split-only plans without DNS retain the system resolver. A default without DNS sets a sink at `192.0.2.253` and drops packets to it. Private DNS and app-specific resolvers need separate coverage.
- On a normal restart or power-off, Android tells the running service to save the active slot IDs and boot counter in private credential-protected storage. WireGuard tries to restore those slots once after the next unlock, even if another restart occurred while locked or the manager opens first. After upgrading from 1.0, start the tunnels you want once.
- Stopped, failed and blocked tunnels are excluded. Stopping the app from Android's Active apps panel leaves no running service to save the list. Stopping a user profile does not count as a device shutdown. Use the power menu to test a restart. A forced reset, `adb reboot`, power loss or process death before the shutdown broadcast can leave nothing to restore.
- Restore requires prior VPN approval. WireGuard checks all networks Android reports before requesting the VPN once, including per-app VPNs. It skips restore if it sees a VPN or cannot determine a network's capabilities. Another VPN starting at exactly the same time can still race that check. No approval prompt appears at boot. If startup fails, open WireGuard and start the tunnels manually. Traffic before restore is not protected.
- The foreground VPN stops on revocation. Process death, force-stop and reboot can release capture. There is no always-on or lockdown support. The lab has no kernel service or hardware sign-off. The service keeps parsed keys in memory while active. Never use production profiles or share build directories.

## Build and verify

Use Linux x86_64, Bash, Info-ZIP unzip, Go 1.23.1 or newer with a host C compiler, JDK 21, Android SDK platform 35, build-tools 35.0.0 and NDK r27d. Set `ANDROID_HOME` and `ANDROID_NDK_HOME`. From the manifest checkout, use a new owner-only directory outside Git. The Live build downloads ZXing Core 3.5.4 from Maven Central with curl and verifies the SHA-256 digest. For offline builds place the same artifact in the output directory as `zxing-core-3.5.4.jar` before running the checks. The APK includes the [ZXing license](assets/ZXing-LICENSE.txt).

```bash
umask 077
out=$(realpath "$(mktemp -d ../wg-live.XXXXXXXX)")
wg=networking/wireguard
"$wg/Live/check.sh" "$out"
"$wg/Manager/check.sh" "$out"
apps/Assistant/build.sh "$out" "$wg/ProbeApp"
"$wg/ProbeApp/check.sh" "$out/ProbeApp.apk"
(cd "$wg/peers" && go mod verify && go vet ./... && go test -race ./... &&
    CGO_ENABLED=0 go build -trimpath -o "$out/peers" . &&
    CGO_ENABLED=0 go build -trimpath -o "$out/relay" ./cmd/relay)
```

### ARM64 and product packaging

The default build above produces the x86_64 emulator APK. For the OnePlus 8 Pro, use a separate private directory. Keep the APK, signing files and build intermediates outside Git.

```bash
umask 077
arm=$(realpath "$(mktemp -d ../wg-arm64.XXXXXXXX)")
WG_ABI=arm64-v8a networking/wireguard/Live/check.sh "$arm"
sha256sum "$arm/Live.apk"
unzip -p "$arm/Live.apk" lib/arm64-v8a/libwg.so | sha256sum
```

Stage only `Live.apk` as an ordinary app with a dedicated, stable product signing identity. The disposable build signer is for testing. The package needs no shared UID or privileged grants. Keep `testOnly=true`. Preserve the Settings actions documented above. Use the matching ABI for each image. A change of signing identity prevents an in-place app update.

The APK loads `lib/<abi>/libwg.so` directly with `extractNativeLibs=false`. Keep the library uncompressed and aligned to 16 KiB through product signing. On the final signed APK, run the check again with the same SDK and NDK.

```bash
networking/wireguard/Live/verify-apk.sh arm64-v8a "$signed_apk"
```

The verifier checks the signature, package and entry points, permissions, ZIP storage and alignment, ELF machine and segments, shared dependencies and all five JNI exports. For an emulator image, use `x86_64` instead. Compare the extracted library digest with the original after re-signing. The APK digest changes with the signature.

### Native loopback test

On Linux with unprivileged user and network namespaces, run this after downloading the Go modules. The test opens UDP sockets only in an isolated network with loopback as its sole interface.

```bash
(cd networking/wireguard/Live/native &&
    unshare -Urn bash -ec 'ip link set lo up; WG_TEST_LOOPBACK=1 go test -race -count=1 -v ./...')
```

Four independent pairs use the native packet channels, fresh keys and both inner IP families. Each client closes once. Its channel must signal a hangup, all three other links must transfer packets and advance counters, and the replacement must handshake and transfer again. This test runs on the host. Android routing, JNI loading, VPN consent, DNS behavior and physical hardware require separate checks.

## Four independent peers

Run `"$out/peers" -dir "$out/run" -count 4 -timeout 15m` in another shell and wait for `status.json`. The [fixture](../peers/README.md) runs entirely on loopback. Use a new, unlocked disposable guest and explicitly set `ANDROID_SERIAL` to its serial. Verify the AVD name before installation. No rooted bridge, host interface or system routing change is needed.

The optional Seed instrumentation imports four freshly generated configurations and a fifth conflicting default into an empty vault. It checks encrypted reload and never starts the VPN. **Seed.apk, its intermediate APKs and staged assets contain disposable private keys.** Keep them private, uninstall Seed immediately and discard its artifacts after testing. No seeding component ships in Live.apk.

```bash
"$wg/Live/tests/seed.sh" "$out" "$out/run"
adb -s "${ANDROID_SERIAL:?}" emu avd name
adb -s "$ANDROID_SERIAL" install -t "$out/Live.apk"
adb -s "$ANDROID_SERIAL" install -t "$out/ProbeApp.apk"
adb -s "$ANDROID_SERIAL" install -t "$out/Seed.apk"
adb -s "$ANDROID_SERIAL" shell am instrument -w -r org.jesusos.wgseed/org.jesusos.wgmanager.Seed
adb -s "$ANDROID_SERIAL" uninstall org.jesusos.wgseed
```

Require `import=PASS`. Open **WireGuard**. Switch on A and B (`tunnel 1` and `tunnel 2`). B owns both defaults and DNS at `10.73.2.1`. A, C and D own more specific IPv4 /24 and IPv6 /64 routes. Run the first command. Switch on C and D and try `tunnel 5`. Require a conflict with `tunnel 5` still off. Run the second command.

```bash
adb -s "$ANDROID_SERIAL" shell am instrument -w -r org.jesusos.wgprobe/.Probe
adb -s "$ANDROID_SERIAL" shell am instrument -w -r org.jesusos.wgprobe/.ConcurrentProbe
```

Require `result=PASS`. Each concurrent stream requests its own HTTP body and direct DNS answer for `probe.invalid`. When all peers are up, the first IPv4 HTTP and direct DNS round on B must succeed. It triggers an uncached Android resolver A query (`early_android_dns`). Another query runs after all streams finish (`android_dns`), including after an outage. Both must return B's address. The fixtures do not forward general Internet requests.

To measure **cold app startup** separately, run the following with all peers up. This adds an uncached resolver query immediately after submitting the streams, before waiting for any reply. The probe waits for the cold query to finish or time out before checking the first B round and running `early_android_dns`. That round can finish while the cold query is in progress. A false `cold_android_dns` fails the run even if both subsequent checks pass. Do not combine it with `outage`.

```bash
adb -s "$ANDROID_SERIAL" shell am instrument -w -r -e cold_dns true org.jesusos.wgprobe/.ConcurrentProbe
```

### Drop and recovery

Repeat with `id=a`, `b`, `c` and `d`. Use the peer's private directory for control and snapshots. Wait until the selected state is `dropped` before taking the first snapshot. Start the following probe and tap **Restart** on just the dropped tunnel's page while it runs.

```bash
id=a
cd "$out/run"
echo "drop-$id" >next && mv next control
sleep 2
jq -e --arg id "$id" '.[$id].state == "dropped"' status.json
cp status.json "$id-before.json"
adb -s "$ANDROID_SERIAL" shell am instrument -w -r -e seconds 23 -e outage "$id" \
    org.jesusos.wgprobe/.ConcurrentProbe &
probe=$!
sleep 8
cp status.json "$id-silent.json"
echo "up-$id" >next && mv next control
wait "$probe"
sleep 2
cp status.json "$id-after.json"
cd -
jq -se --arg id "$id" -f "$wg/Live/tests/verify.jq" "$out/run/$id-"{before,silent,after}.json
```

Require both a passing app report and a true counter check. Each selected family must have at least one paired timeout, then a successful final round. A mixed round straddles recovery with one timeout and one success. Any error, or any timeout on another stream, fails the probe. The peer check requires unaffected counters to advance during the silent interval, selected counters to stay fixed, new discards only at the selected listener and a newer handshake after recovery. Normal rekeying can refresh other handshake times. Stop the tunnels, send `stop` through the control file, verify `running: false` and discard the writable guest disks.

### Private Boat test transport

For remote testing, run the same four peers on a fresh small private Boat sandbox with a short TTL, no environment, snapshots or monitoring, outbound networking denied and inbound access limited to the operator. Copy only the two fixture binaries there. The tested host had no IPv6 route to the sandbox and Boat's port forward carried TCP. The following **test-only relay** frames encrypted UDP datagrams over four TCP connections through one private forward. The Android app has no Boat or relay dependency.

1. Beside the peers, run `./relay -server -status run/status.json -port 38121` after startup.
2. Privately copy the four generated client files and status to a new owner-only local directory. Use this directory as the seed input. Run `boat forward "$box" --bind 127.0.0.1 --local 38123 --remote 38121` and `"$out/relay" -status "$out/run/status.json" -port 38123` locally. The relay uses the same UDP port numbers on both loopbacks.
3. Run the app probes locally. Perform all control writes and peer counter snapshots on Boat. Stop the peer process, both relay ends, forward and sandbox. Remove local test credentials. The relay changes latency and loss behavior. This test does not measure Internet UDP reachability.

## JesusOS emulator results

On 2026-12-28, the Android 17 x86_64 JesusOS userdebug build `jsef05619630` matched all four boot image checksums. On one fresh guest, UID 10206 passed the two-peer probe and the four-peer background check after leaving the activity. Android rejected a competing default. Each row below is a separate 23-second Boat run with eight parallel streams. Counts are successful HTTP plus direct DNS rounds per family.

| Dropped and restarted | Selected IPv4 / IPv6 | Other six streams, each | Additional dropped datagrams in sampled interval | Android DNS after recovery |
| --------------------- | -------------------- | ----------------------- | ------------------------------------------------ | -------------------------- |
| A                     | 9 / 9                | 16                      | 13                                               | Pass                       |
| B                     | 11 / 11              | 18–19                   | 11                                               | Pass                       |
| C                     | 9 / 9                | 17–18                   | 11                                               | Pass                       |
| D                     | 9 / 9                | 17–18                   | 11                                               | Pass                       |

All four counter checks passed. Each target had a paired timeout in each family and a new handshake. The other streams had zero errors or timeouts. No peer observed a decrypted packet addressed to another fixture server. This checks those eight addresses, with no independent capture on the guest's underlying network. It cannot establish leak protection for arbitrary apps, other Android users, Private DNS, VPN loss or handovers.

Earlier runs that began before the drop saw errors on in-flight target requests and one recovery beyond the 26-second window. Android DNS intermittently failed when queried concurrently at startup. The table measures steady loss, restart under load and resolution **after** recovery. Startup DNS reliability remains open. A second fresh guest using direct loopback UDP passed two and four tunnels, including 14 successful rounds per stream before restarting B and 15 afterward, following the final dual-socket guard and counter sampling changes.

### Follow-up on isolated loopback

A separate test build on a fresh guest injected ten consecutive shared TUN poll errors. The pump took 1,001 ms to resume. Injecting each of the three device errors alongside `POLLIN` blocked A while B stayed on its first run. During the hangup, the `silent-a` probe recorded six HTTP and two direct DNS timeouts for A. Both families passed on B with zero wrong destinations. A passed again after restart. The injection code was confined to the temporary build.

With the normal Live APK and four stable tunnels, 32 one-second runs passed. Another 32 launches enabled `cold_dns` and 12 failed the immediate query with `ECONNREFUSED`. All 64 launches passed both the first-round and final Android queries. For the 32 launches with `cold_dns` alone, B recorded 84 IPv4 DNS replies beyond the direct rounds. These match 20 cold successes, 32 early successes and 32 final successes. Each refusal occurred within 3 ms of Android enabling background networking for the probe UID in `dumpsys netpolicy`. Immediate queries also failed without parallel traffic. This suggests a race with Android's UID policy update at app launch. The first-round check measures resolution once the UID can reach B. Cold startup remains intermittent.

A separate 23-second drop and restart of B passed the app and peer counter checks. B recovered with 53 successful rounds per family and a new handshake. Each of the other six streams completed 113 rounds with zero errors or timeouts. All four wrong-destination counters remained zero.

To exercise native closure on another isolated guest, a temporary build set a two-second read deadline on the third device's channel. The read error made wireguard-go close the device. With A and B running, restarting A triggered the deadline and A became **Blocked** before the next probe. The `silent-a` check passed, then restarting A restored both families. In a separate four-tunnel run C closed during traffic. Each other stream completed 109–113 rounds without errors or timeouts. C recovered after restart with 66 successful rounds per family. All wrong-destination counters stayed at zero. The regular build has no read deadline.
