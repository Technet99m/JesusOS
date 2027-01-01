# Phone emulator smoke test

Run on Linux x86_64 with KVM access, a readable `/proc`, Bun, a recent Android
Emulator and Android SDK Platform-Tools. Put the `emulator` and `adb` binaries
on `PATH`. Use a private directory outside this checkout for all evidence.
Allow several GiB per cold boot and additional space for a snapshot.

For signed-out first boot and restart checks with no external network, see [the local T3 runtime](../local-agent/README.md). The `--this-phone` suite uses its own fresh image, an isolated Linux network namespace and the Jelly test driver. The optional `--restart-runtime` phase also requires the debug settings test driver. The older `--assist-role` and `--power` fixture tests require an unassigned role and do not apply to a phone that already has a default assistant.

For deliberate, separately authorized model calls, see the [live T3 lab](live-t3.md). Ordinary runs use no model capacity.

## Test the built image

After building the [phone target](../../PLAN.md#emulator-first), run this in the
same Bash session, with `ANDROID_PRODUCT_OUT` set. Replace the example checkout
and evidence paths with your own.

```sh
manifest=/path/to/JesusOS
evidence=/path/to/private/evidence
bun "$manifest/tools/emulator/smoke.ts" --kind lineage --out "$evidence" --provision --snapshot
```

Add `--checksums "$run/images.sha256"` with the matching build evidence directory to compare the four boot artifact hashes before launch. A userdebug build can reuse the same fingerprint across source changes. Every Lineage run writes the actual hashes to its summary. Add `--panel DIR` for integrated assistant acceptance. A baseline run checks the operating system alone.

The runner presents the built goldfish images to the emulator in the same layout
as the platform's `emu_img_zip` target. It links the QEMU images, kernel, boot
parameters and initial data into a private SDK. Keep the build outputs unchanged
while testing. The runner compares the guest fingerprint with
`$ANDROID_PRODUCT_OUT/build_fingerprint-lineage_sdk_phone_x86_64.txt`. It also
checks the product name, Android API 37, LineageOS 24.0, userdebug, x86_64,
emulator flag and enforcing SELinux on every boot.

`--provision` is an explicit test shortcut for this disposable Lineage image. It
waits for the Welcome activity to hold focus, disables the wizard package
and sets the two setup-complete flags
for user 0. It allows at least 12 seconds for the package state to persist before
a snapshot or reboot and confirms it remains disabled after reboot. If Home
initially resolves to the wizard after reboot, the runner waits up to ten
seconds for the launcher without changing setup a second time. Omit the option to test unassisted startup. A setup wizard or chooser
in place of the launcher fails the Home check. A provisioned result does not
test the first-run wizard.

## Check the installed provider, lock screen and camera

Use a fresh disposable guest for each check. Start with the integrated
[phone product](../platform/product.md), the [platform patches](../../ui/ask/README.md)
and a matching checksum receipt. Build the test driver with
`bash apps/JellySelectionTests/build.sh "$driver"`. Keep the driver and the
[lab controller](../../apps/PhoneAgent/README.md#build-and-validate) outside
the image. Never run these checks on a signed-in or persistent AVD.

```bash
base=(bun tools/emulator/smoke.ts --kind lineage --provision --boots 1
  --checksums "$run/images.sha256" --out "$evidence" --jelly-selection "$driver")
"${base[@]}" --phone-runtime
```

This checks provider DNS and TLS, runs the pinned CLI and verifies that the
installed controller rejects an unknown grant. It temporarily enables the
accessibility service, restores its previous settings and starts no login.

The next two commands require separate authorization for live calls through
the [restricted host adapter](ask-model.ts). Use only synthetic inputs.

```bash
"${base[@]}" --lock-task "$lab"
"${base[@]}" --camera-ask
```

- The lock test installs a matching test-only controller from `$lab`, which
  must also contain `PhoneAgentTests.apk`. Android does not replace the
  persistent built-in controller, so this test needs an image staged without
  `JESUSOS_LOCAL`. It uses a temporary
  PIN, checks cancellation, a wrong PIN and an unrelated unlock, then issues
  one request and completes normal Android authentication. After unlock the
  model operates Settings through Phone Use. The test checks the theme and
  restores the original mode through the UI. It does not capture the keypad.
- The camera test uses the virtual room with two random wall posters. It
  checks that closing or cancelling leaves no request, both answers read the
  current number, and no photo or video appears in the gallery. The model
  receives a frame only on Send. The camera test disables emulator audio.
  The camera and screen labs explicitly register the test host before opening
  the question and disconnect on exit. The registration expires after ten
  minutes without renewal. Reading status or running preflight cannot enable it.
- These two runs exercise a host model. For a private provider test on the
  installed client follow the [manual instructions](../local-agent/README.md#private-test-device).

## Check the reply prompt

The [signed-out shortcut checks](../local-agent/README.md#signed-out-checks)
and the screen lab use the same Jelly driver. Rebuild it before testing.
The assistant must keep focus on **Ask your agent** for over three seconds,
with an empty field, disabled **Send**, no picture, rewrite option or previous
conversation. A fallback dialog must also show **Text only · Screen not shared**.
The driver presses Back to dismiss the keyboard and prompt, verifies focus
returns to the original app and records only the origin and capture stage.

For a separately authorized live run with the same disposable setup and
restricted host adapter as above, use `"${base[@]}" --ask-screen`. This sends
two synthetic questions. The connected host keeps eligible captures on the
picture review screen. Require a confirmed screenshot of Parcel Inbox,
cancellation with an idle outbox, then approval, a matching displayed answer
and a follow-up about the identical image. A second parcel uses Android's
secure window flag. Require capture rejection, the text prompt over the
parcel and an idle outbox. The driver attaches without restarting the parcel.

On a separate fresh guest, add `--agent-mode` to exercise single-tap Send
instead of review. After reboot, turn off phone access in T3 Code settings.
Assist from Home must now open only the text prompt, with capture skipped,
an idle outbox and the same System UI process. Neither variant exercises a
signed-in account on the phone.

## Test a stock SDK image separately

From this checkout, point `--image` at an installed Android SDK system image.

```sh
bun tools/emulator/smoke.ts --kind stock --out "$evidence" \
  --image "$ANDROID_HOME/system-images/android-37.0/default/x86_64"
```

Stock runs are labelled in the output path and summary. A missing browser is a
reported skip on stock only. Stock runs cannot establish the Lineage milestone.

## Acceptance, reset and diagnosis

Each run creates a new private directory. Each of the two cold boots uses its
own fresh phone AVD, writable disks, home directory and ADB server. The runner
requires KVM, uses software graphics, wipes this new AVD and disables automatic
snapshot loading and saving. **To reset, rerun the same command.** Existing AVDs
are never selected. The runner checks that its own processes hold the expected
loopback listeners before issuing targeted ADB commands. It disables USB,
mDNS and automatic emulator scans on its private ADB server.

1. Wait for `sys.boot_completed=1` and a fresh kernel boot ID. Timing starts
   before server and emulator launch. Reboot timing starts before `adb reboot`.
2. Resolve Home and Settings, launch each and check its focused window twice.
   Capture PNGs when supported. Check guest networking with a unique HTTP
   request to a host loopback fixture through the emulator's `10.0.2.2` alias.
   Allow about 45 seconds for Android to bring up its first route.
3. Launch the browser with the local URL. Lineage requires Jelly in focus and
   a request reaching the fixture. This checks guest-to-host TCP and HTTP.
   External DNS, Internet access and page rendering require separate checks.
4. Check the `system_server` PID, inspect recent crash entries, then reboot.
   Require a different kernel boot ID, recheck image identity, return to Home
   and inspect the crash buffer again.

Use these options for focused runs.

| Option                  | Effect                                                                                                                                                                                                                                                                          |
| ----------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `--timeout 300`         | Budget in seconds per boot or reboot, from 1 to 1800. ADB commands and teardown have separate limits.                                                                                                                                                                           |
| `--boots 1`             | Single cold boot plus reboot for diagnosis. Two cold boots are required for acceptance.                                                                                                                                                                                         |
| `--port 5580`           | Even console port from 5554 through 5682. The next port and console port plus 10000 must also be free.                                                                                                                                                                          |
| `--snapshot`            | Save and confirm a named `clean` snapshot at Home on the final cold boot, before opening Settings, browsing or installing fixtures. Saving can fail on unsupported emulator configurations.                                                                                     |
| `--restore-snapshot`    | Also load the snapshot in the same session. Verify a later marker file disappeared, the boot ID and system server PID stayed the same, SELinux is enforcing and Home returns. Verify the marker is still absent after reboot. Implies `--snapshot`.                             |
| `--fixtures DIR`        | Run the project's disposable APK checks once after the final reboot. Supply a trusted directory with `Assistant.apk`, `TestTarget.apk` and `FixtureTests.apk`.                                                                                                                  |
| `--assist-role`         | Requires `--fixtures`. Temporarily select the test assistant on an unconfigured guest. Invoke it via the system Assist key from Home, Settings and the browser. Back must restore focus to the source component.                                                                |
| `--phone-use DIR`       | Provide TestTarget and [PhoneUse and PhoneUseTests](../../apps/PhoneUse/README.md) signed with the same local fixture key. Exercise the scripted form with consent, interruption and lock tests.                                                                                |
| `--panel DIR`           | Exercise the [local assistant](../../tools/platform/product.md), reboot persistence and share consent with `PanelTests.apk`. Lineage requires the built-in package. Stock also needs a locally built `JesusAssistant.apk` for sideloading. Run separately from `--assist-role`. |
| `--interrupt DIR`       | Exercise interruption of pending clock approvals and shared or selected text previews with [PanelTests.apk](../../apps/PanelTests/). Use `--boots 1 --provision --checksums FILE` on the integrated image, without other suites or snapshots.                                   |
| `--power`               | Requires `--panel DIR`. Temporarily use a single long power press to invoke the panel from Settings. Verify that power with volume up is mapped to the power menu. Restore both settings.                                                                                       |
| `--linked DIR`          | Run the [synthetic linked-thread contract](../../apps/LinkedTests/) with `LinkedTests.apk`. The guest calls an isolated host fixture over loopback. No real T3 connection or credentials are used.                                                                              |
| `--selection-menu DIR`  | Check discovery, preview, discard and unchanged source text from an ordinary Android editor on [the integrated image](../../apps/SelectionMenuTests/). Use `--provision --checksums FILE` without WireGuard.                                                                    |
| `--jelly-selection DIR` | Discard both [Jelly comment previews](../../apps/JellySelectionTests/), then save one quote with an instruction and verify both after reboot. Use a fresh integrated guest with `--boots 1 --provision --checksums FILE`.                                                       |
| `--profile-users DIR`   | Check [WireGuard storage and Android Keystore separation](../../networking/wireguard/ProfileTests/) under two Android users. Creates and removes a temporary background user on a fresh Lineage guest. Use only with `--boots 1 --provision --checksums FILE`.                  |
| `--wg-manager DIR`      | Run [profile management](../../networking/wireguard/Manager/) checks on a fresh guest with two test APKs. Uses encrypted storage and simulated switches. No rooted bridge is required.                                                                                          |
| `--wireguard DIR`       | Run the [dual-tunnel WireGuard test](../../networking/wireguard/README.md) after the last reboot. This opt-in test alone restarts the disposable guest's debug bridge as root and then unroots it.                                                                              |
| `--wg-users`            | In a separate Lineage WireGuard guest, swap tunnel access between the owner and a temporary second Android user. Requires both `--wireguard DIR` and `--debug-settings DIR` with the checks below.                                                                              |

For a separate Lineage WireGuard guest, add `--debug-settings DIR` with
`DebugSettingsTests.apk`. This explicitly opts into the temporary **Rooted
debugging** switch through Settings in that disposable userdebug guest. Use
`--boots 1 --checksums FILE --provision --wireguard DIR` and omit snapshots and
all other suites. See the [reproduction steps](../../networking/wireguard/README.md)
for cleanup and security boundaries.

The two assistant checks require an unlocked, provisioned Android 17 guest with
no existing assistant. The runner refuses to displace another assistant. Each
check restores the empty role. The default check injects Android's Assist key.
On Lineage, `--power` also injects Meta+Space into Android's input dispatcher
from Home, Settings and Jelly. Android 17 maps this shortcut to Launch Assistant
in `InputGestureManager.initSystemShortcuts` in `frameworks/base`. The focused
app can capture the shortcut. After each invocation the panel must open and
Back must restore focus to the same activity component. This check cannot tell
whether Android recreated the activity. It skips keyboard hardware, emulator
key forwarding and the guest's input reader.
The long press test changes two settings only in this disposable guest. It does
not open the power menu or exercise emergency gestures. The panel test requires
English and a clean app profile.
Build the test driver into a private directory with
`apps/Assistant/build.sh "$out" apps/PanelTests`. For the separate stock
control, also run `apps/Assistant/build.sh "$out" apps/JesusAssistant`.
Use `--panel "$out"` in either case. Keep fixtures and their signing keys
out of the product source tree.

Check `summary.json` for image source, requested options, timestamps and passed
cycles. Each `cold-N/events.json` contains the launch arguments, timings, IDs,
identity, checks, installed fixture APK hashes and screenshot status. A nonzero exit means at least one check
failed. Inspect `emulator.log` and `adb.log` even if Android never started.
Additional evidence can include `adb-error.log`, `failure.log`, `crash.log`,
`routes.log`, `probe-error.log` and `failure.png`. Each text log retains at most 128 KiB. Raw
screenshots and local log excerpts are private. Keep the entire output directory
out of Git and shared reports. Never sign into personal accounts on these AVDs.
The runner generates one private ADB key pair before starting either process. It removes the pair and console token from the private
home at shutdown. Use `--restore-snapshot` for an immediate round trip.
Restoring in a later session with a new ADB key may require authorization.
The repeatable reset path always uses a new AVD.

## Check a completed run offline

Use the directory printed after `Evidence` and the checksum file from the corresponding build.

```sh
bun tools/emulator/acceptance.ts "$baseline" --checksums "$baseline_build/images.sha256"
bun tools/emulator/acceptance.ts "$integrated" --require-restore --require-provision --require-power --integrated --checksums "$integrated_build/images.sha256"
bun tools/emulator/acceptance.ts "$stock" --stock
```

The checker reads the summary and both event logs. It requires two wiped boots,
two reboots, four different boot IDs, one image identity, enforcing SELinux,
Home, Settings, a browser request, a stable system server and crash checks.
The checker verifies any requested save or restore. Pass `--require-restore`
to reject runs without a verified rewind. When the run includes `--linked`,
the checker requires three distinct process IDs and two saved uncertain
states. Seven ordered calls include one launch and two identical follow-up
attempts. Only the first send creates a message on the synthetic host. This
checks the client's recovery under simulated deduplication. Live T3 delivery
guarantees remain unverified.
`--integrated` requires `--checksums` and checks for the system assistant before and after reboot, the role and return checks,
local thread persistence, share consent and a separate selected-text preview that returns no data to its caller. Use the checker from the matching source revision for older evidence. Stock requires the WebView shell
and cannot satisfy either Lineage check. Integrated checks also require one
recorded installation of `PanelTests.apk` before the first panel check, with
no installations on the first cold boot.

For a panel run, optionally with the linked fixture, save a checksum list
from the trusted APK directory **before** running the emulator. Pass the
list to the offline checker to verify the recorded APK names, order and
SHA-256 values. This example uses the same private build directory for
`--panel` and `--linked`. For separate directories, run `sha256sum` inside
each one and combine the rows in a single list.

```sh
apks=/path/to/private/fixture-apks
(cd "$apks" && sha256sum PanelTests.apk LinkedTests.apk) > "$evidence/panel.sha256"
# After the run, use its Evidence directory as "$integrated".
bun tools/emulator/acceptance.ts "$integrated" --integrated --checksums "$integrated_build/images.sha256" --panel-checksums "$evidence/panel.sha256" --require-restore --require-provision --require-power
```

Omit `LinkedTests.apk` if the run omits `--linked`. For a stock panel
control, include `JesusAssistant.apk` in the list and use `--stock` in
place of `--integrated --checksums FILE`. Omit `--require-provision` on
stock. The checker requires bare filenames and rejects missing, duplicate
or extra entries and installations. With `--panel-checksums`, it checks
panel results on both kinds of image and reports `panelReceipt: true`.
The built-in app on Lineage is covered by the image receipt.

Use `--require-power` to require a tested long press and restoration of both
effective values and stored settings. On Lineage a power run also requires all
three Meta+Space invocations in order. Check older runs without these events
with their original checker. Use `--require-provision` for the two
explicitly provisioned boots. Provisioned integrated runs require a check
after each reboot that the setup wizard remains disabled. Older baseline
runs without that check report `provisionPersisted: false`.

The JSON result lists timings and any requested options outside the check in
`notChecked`. Review those events separately. The checker compares recorded
image hashes to the supplied receipt. It cannot authenticate logs or verify
current disk images. Exit codes are 0 for success, 1 for incomplete or
inconsistent evidence and 2 for invalid arguments.

Run the tests from the manifest checkout with `bun test tools/emulator`. The
smoke tests put fake CLI executables on an isolated path, use loopback sockets
and create test directories under `TMPDIR`. No SDK, KVM access or device is
needed for those tests.
