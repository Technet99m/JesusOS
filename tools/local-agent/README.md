# Running an agent on the emulator

There are two separate paths. Both target the checked x86_64 JesusOS 24.0
userdebug phone. Keep all payloads, test signatures and evidence outside Git.

## Integrated client

The **T3 Code** icon opens the [signed native client](../native-agents/README.md) when installed.
Without it, the icon opens the bundled T3 Code 0.1.18 web client in Android WebView.
The **Web client** row in Android’s T3 Code settings also opens that version.
The phone adapts [direct links to Quick Chats](jesusd/web.md#quick-chat-links) in the staged client.
The assist gesture uses a [native reply stream](jesusd/replies.md) over the current app. This is an unofficial integration for a private
emulator. It uses the same release as the on-phone server. Android init starts
a dedicated service after first unlock. Only the owner profile is supported.
The service runs as UID 5901 and keeps state in private, credential-encrypted
storage under `/data/misc_ce/0/jesusos`. The app connects over a Unix socket.
The service checks its Android peer's UID and SELinux domain.
The server and the CLI share a local base directory and the
Projects workspace. The [bridge](t3bridge/README.md) verifies the loopback
server before sending a session credential. Thread creation sends no model
prompt. The [local gateway](jesusd/web.md) authenticates the WebView with a
private session. The client handles the composer, streaming, history and
environment settings. For linked servers, use HTTPS with a certificate
trusted by Android. The WebView blocks cleartext LAN addresses and does
not accept custom certificate exceptions for linked hosts. Reopening T3 Code
preserves the current page while the client is alive and the gateway address
and certificate are unchanged. A running turn may outlive the view, so check
its history before resending.

The sign-in prompt uses a local indicator of a saved account. The service
checks file metadata only. A saved sign-in can still expire or be revoked.

If the provider reports **workspace routing discovery failed** just after
boot, wait for Android to get online, then tap **Refresh Codex provider status**
in the provider banner. That checks the provider again. If the local service cannot
start, use **Try again**. Long-press **T3 Code** and open **Settings** to
check the connection or manage sign-in. Keep app data intact.

The service offers the JesusOS theme in light and dark when the server
has no theme collection or saved theme or appearance preference. It preserves
explicit server choices. The upstream client applies a new server default
once. If you previously chose a colour scheme only in the web client, you
may need to reselect it after upgrading.

New installations and old settings without a saved mode default to requiring
approval. New [Quick Chats start in Full access](jesusd/README.md#full-access-chats)
whatever that default says. Explicit choices, existing drafts and existing threads can differ.
The upstream UI can run commands as the runtime user. Check its access mode
before sending and use a dedicated test account. The camera and lock screen
actions have their own consent flows. Only use trusted projects on this
development image.

### Supervised shell commands

Keep **Supervised** selected and inspect the full command and working
directory at every prompt. This emulator kernel lacks the user and PID
namespaces needed by Bubblewrap. For `uname -a`, the first **Command approval**
asks to attempt the command in the sandbox. The second prompt reads
**command failed; retry without sandbox?** Approving that retry runs
the command without the CLI sandbox. Android still enforces SELinux,
but UID 5901 can read its own provider credentials and change its files.
Decline unfamiliar commands and avoid session-wide approval. Use a linked
Linux environment with working sandbox support for untrusted work.

The image installs the pinned code-mode host and `rg` beside the CLI in
`/product/bin/jos`, with Bubblewrap under `codex-resources/bwrap`.
The runtime sets `SHELL=/system/bin/sh`. The CLI may display `/bin/sh`,
which resolves to the Android shell on this image. Updating the app alone
cannot repair a missing product executable.

For a cold upgrade, shut down the emulator and back up the entire AVD
directory and its companion `.ini` file, preserving timestamps. Point the
existing AVD's `image.sysdir.1` and `tag.id` at the new matching image.
Keep all data disks, overlays, keys and metadata together. Boot without
loading or saving snapshots and omit `-wipe-data`. Verify existing history
before sending a new prompt. Keep the backup until the upgrade is verified.

### Private test device

Use an owner-only, persistent x86_64 test AVD and a test account. Keep the
emulator window private. Disable screen sharing, recording, snapshots and
automation during sign-in. On this userdebug emulator, the instructions
are visible in a mirror. The code is hidden until you explicitly tap
**Show code on mirrors (test emulator)**. Do this only on a private display.
Keep the emulator awake until the attempt completes.
The userdebug image and its shared runtime UID are for
development. Anyone who controls the emulator host can access guest data.

1. Unlock Android at least once. Open **T3 Code**, then **Sign in** → **Start sign-in**.
   On another trusted device, open the exact official address shown and enter the code
   there. Never put it in a message, a command or a test report. Wait for
   confirmation on the phone. Home and reopening T3 Code keep the attempt
   alive while the app process runs. Returning hides the code from mirrors
   again. Back, Close, Cancel, a locked device or process death stop the
   attempt. Use **Try again** to request a new code after a failure. A new
   sign-in can replace a revoked session.
2. For a camera question, open the regular unlocked
   Camera, tap **Ask**, review the image, type the question and tap **Send**.
   For camera tests use the emulator's virtual cameras, for example
   `-camera-front emulated -camera-back virtualscene`. With both cameras
   disabled, Aperture can exit during CameraX initialization.
   **New photo** takes another frame for a follow-up. The app never saves
   the image to the gallery. On a normal phone the destination is your model
   provider. Only an explicitly connected image lab can use the host relay.
   Check the destination before sending. A change requires a new decision.
3. For the Settings test, set a PIN and turn dark theme off. Long-press **T3 Code**
   and open **Settings** → **Phone access**, read the warning, enable it, then enable
   **Phone Use** in Android Accessibility settings. Use the English UI. Lock
   and wake the device. Hold **Ask the agent** at bottom left, type “Turn on
   dark theme”, tap **Ask**, and unlock normally. Leave the phone untouched
   while the agent navigates Settings. Stop or take over to interrupt it.
   Only this specific setting is supported. Verify the switch in Display.
4. With both toggles enabled, try “Open Clock” in a local T3 chat.
   Supported apps are available without further prompts. Ask “Which apps can you use?”
   to list them, or exclude apps under **Phone access** → **Manage app access**.
   Keep T3 in front until the app opens. See [Phone Use](../../apps/PhoneAgent)
   for screen sharing, task limits and a disposable Contacts check.
5. After testing, disable Phone Use and Phone access separately. Turning them
   off does not revoke the provider sign-in or undo an applied change.

The installed controller checks the task grant and the runtime's Unix socket
credentials and SELinux label. The launcher supplies the task UUID over a private pipe.
Processes sharing the runtime UID and domain are inside the trust boundary.
The system app has no host decision provider. A disposable lab APK changes
that for the host-backed Settings test only.

### Signed-out checks

Use the verified disposable guest command below with a normal guest network
and replace `--this-phone` with `--phone-runtime` to check Android DNS and
TLS for the sign-in and model endpoints, the CLI and rejection of an unknown
grant through the installed controller. This starts no login or model turn.
Run `--camera-ask` and `--lock-task "$lab"` on separate fresh guests with the
restricted host adapter and synthetic inputs. The latter takes the lab
directory described in the [controller tests](../../apps/PhoneAgent/README.md).
Neither run establishes a signed-in guest result.

The product build installs the pinned read-only server, web client and notices in
`/product/bin/jos`. It replaces the pinned executable's ELF interpreter path
with the bundled Debian loader, leaving the executable offsets intact.
It includes the [upstream MIT notice](T3-LICENSE) and the client's
third-party notices. Review the [upstream branding policy](https://github.com/pingdotgg/t3code/blob/v0.1.18/TRADEMARK.md)
and the licensing of bundled dependencies before distributing an image.

The product includes a service policy for this emulator. It leaves the Android
app syscall filter intact and copies no accounts. Keep the test kit below out of the image.

## Disposable Linux verification

Use a private Linux amd64 workspace with Go 1.25, GCC with static glibc,
Python 3.11+, GNU tar, dpkg-deb, curl, readelf, Git and Bun. Building the
Debian file tree needs the ability to assign numeric owners. Use an empty
private directory on a Linux filesystem. The [release pins](ARTIFACTS.md)
and the Debian closure are inputs to the local build.

```sh
export JESUSOS_LOCAL=/root/dev/JesusOS-local
umask 077
mkdir -p "$JESUSOS_LOCAL"
bash tools/local-agent/rootfs.sh build
bash tools/local-agent/artifacts.sh fetch
bash tools/local-agent/rootfs.sh verify "$JESUSOS_LOCAL/bin/t3"
```

Keep JESUSOS_LOCAL exported for both [product staging and verification](../platform/product.md).
After building, use the image receipt, product output and emulator PATH from
the [phone instructions](../../README.md#build-and-test-the-phone).
Build [JellySelectionTests](../../apps/JellySelectionTests/) separately.
Run the launcher check in a fresh Linux network namespace with only loopback.
It refuses non-loopback addresses. The emulator and private debug bridge
inherit the isolation, so the phone has no route to a computer or the internet.
The following example uses a systemd user manager with private networks enabled.
Keep the emulator, bridge, SDK and Bun on PATH.

```sh
systemd-run --user --collect --wait --pipe --working-directory="$PWD" \
  -p PrivateNetwork=yes -p UMask=0077 -p RuntimeMaxSec=1050 \
  --setenv=PATH --setenv=ANDROID_PRODUCT_OUT --setenv=TMPDIR \
  bun tools/emulator/smoke.ts --kind lineage --boots 1 --provision \
  --checksums "$run/images.sha256" --out "$evidence" --this-phone --jelly-selection "$driver"
```

The test opens **T3 Code** from Home, chooses **Not now** on the sign-in offer
and checks the client before and after returning Home and reopening it.
On images with the mobile package, require the native empty thread list,
**New thread** and **History**. Then open **Web client** in T3 Code settings
and verify the signed-out **This phone** composer. Web-only images must open
that composer directly. A missing Home icon still fails the run.

Long Power and Meta+Space from Settings and long Power from Home after reboot
must open a focused, empty [text prompt](../emulator/README.md#check-the-reply-prompt).
After dismissal, focus must return to the original app. The runner explicitly
launches T3 Code to check recovery after force-stopping the client packages
and after reboot. It never signs in or submits a prompt.
The test skips the Android setup wizard on fresh data. It does not set a role
or supply a URL or account. To also exercise a service restart, append
`--restart-runtime "$debugKit"` with the DebugSettingsTests APK directory.
Only after the reboot check, this option temporarily enables guest root
debugging, restarts the named init service, checks that both process IDs changed under UID 5901,
restores the shell and switch and rechecks the launcher client and WebView.

The second path stages the complete Linux userland on a disposable guest.
It needs the separate Phone Use test kit (PhoneAgent.apk and phone-mcp built
for the emulator UID 5901) and DebugSettingsTests.apk. Use a fresh output path.

```sh
bash tools/local-agent/stage.sh "$phoneKit" "$debugKit" "$JESUSOS_LOCAL/kit"
bun tools/emulator/smoke.ts --kind lineage --boots 1 --provision --checksums "$run/images.sha256" --out "$evidence" --local-agent "$JESUSOS_LOCAL/kit"
```

The test enables rooted debugging through Settings and temporarily enables
the test accessibility controller. A root helper makes private mounts and
a chroot, closes extra descriptors, disables core dumps, sets no-new-privileges
and drops to UID/GID 5901 with only the inet group and no capabilities.
The emulator kernel rejected a new PID namespace, so the helper uses a
read-only bind of Android procfs in that case. This inherits the debug
bridge's SELinux domain. It is **only a compatibility test**. The launcher
never uses this helper. Root debugging and accessibility settings are
restored, then the emulator exits. Do not put real accounts in the test.

- The signed-out probe creates two Codex threads in separate workspaces,
  persists marker items, restarts, reads and resumes them, and calls the
  Android phone status tool before and after restart.
- The offline check uses a scripted Responses API on guest loopback. Real
  Codex requests a tool, reads its result, streams a reply, handles an
  interruption and resumes. This demonstrates transport and lifecycle only.
- The headless T3 test checks loopback binding, refusal without authentication,
  project add/list/remove and orderly shutdown. It never starts a model turn.

A separate [session adapter](session/README.md) speaks to the private
on-phone conversation screen. It is not a T3 thread or a sign-in flow.
No signed-in cloud turn is implied by these tests.
