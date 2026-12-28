# WireGuard lab for JesusOS

Install the **Live** variant on a fresh x86_64 Android 13+ emulator. It uses the same package name as the [offline Manager](../Manager/README.md). Choose one per guest. This test APK is separate from the product image.

Paste a disposable [supported configuration](../profiles/README.md#import), validate it and choose **Save encrypted**. Repeat for each tunnel. Start a profile, approve Android's VPN prompt and tap **Start** again. The service continues when the activity closes. VPN consent affects the whole Android profile, so use a guest without another VPN or any personal accounts.

- Each entry owns its keys, UDP sockets and wireguard-go device. A profile can have several peers. Status shows the most recent handshake across those peers and sampled WireGuard byte counts including protocol overhead. A handshake time describes past activity. It cannot establish current reachability.
- **Restart** replaces only that device, carrying sampled totals forward and retaining its routes. A failed start after capture keeps traffic reserved for a retry. **Stop** explicitly releases the routes and resets the counters. Traffic may then use the default tunnel or underlying network. Delete a stopped entry to remove its stored key.
- One Android TUN captures the [policy](../policy/README.md) routes. Each device exchanges packets with the service through a private datagram socket pair. The service protects both outer sockets before applying peer settings. It checks the current attempt and longest prefix for outbound destinations and decrypted sources. A silent peer remains the owner of its routes. Other tunnels never become retry targets.
- Apps see stable TUN addresses `192.0.2.254` and `fd73:ffff::2`. The service maps these to one configured client address per family, updating checksums in each direction. Those synthetic addresses are unavailable as destinations. Use numeric endpoints. The lab uses MTU 1280 and rejects smaller configured values. It handles unfragmented TCP, UDP and ICMP echo. It drops IP options, fragments, IPv6 extension headers, ICMP errors and other unsupported protocols.
- A single DNS owner supplies Android's VPN resolvers. Split-only plans without DNS retain the system resolver. A default without DNS sets a sink at `192.0.2.253` and drops packets to it. Private DNS and app-specific resolvers need separate coverage.
- The foreground VPN stops on revocation. Process death, force-stop and reboot can release capture. There is no always-on or lockdown support. The lab has no kernel service, ARM64 build or hardware sign-off. The service keeps parsed keys in memory while active. Never use production profiles or share build directories.

## Build and verify

Use Linux x86_64, Bash, Go 1.23.1 or newer with a host C compiler, JDK 21, Android SDK platform 35, build-tools 35.0.0 and NDK r27d. Set `ANDROID_HOME` and `ANDROID_NDK_HOME`. From the manifest checkout, use a new owner-only directory outside Git.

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

Require `import=PASS`. Open WireGuard lab. Start A and B (slots 1 and 2). B owns both defaults and DNS at `10.73.2.1`. A, C and D own more specific IPv4 /24 and IPv6 /64 routes. Run the first command. Start C and D and try slot 5. Require a conflict with slot 5 still stopped. Run the second command.

```bash
adb -s "$ANDROID_SERIAL" shell am instrument -w -r org.jesusos.wgprobe/.Probe
adb -s "$ANDROID_SERIAL" shell am instrument -w -r org.jesusos.wgprobe/.ConcurrentProbe
```

Require `result=PASS`. Each concurrent stream requests its own HTTP body and direct DNS answer for `probe.invalid`. An uncached Android resolver A query after the streams must return B's address. The fixtures do not forward general Internet requests.

### Drop and recovery

Repeat with `id=a`, `b`, `c` and `d`. Use the peer's private directory for control and snapshots. Wait until the selected state is `dropped` before taking the first snapshot. Start the following probe and tap **Restart** on just the dropped profile while it runs.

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
