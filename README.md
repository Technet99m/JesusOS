# JesusOS

JesusOS is an independent Android project based on [LineageOS 24.0](https://github.com/LineageOS/android/tree/lineage-24.0) (Android 17). Development starts in the **x86_64 Android Emulator**. The OnePlus 8 Pro (`instantnoodlep`) is the first physical target.

The goal is a touch-first Android phone for everyday use and a Linux workspace for its owner and their agents. T3 Code should be easy to reach from the Home screen and in the app list, connected to **This phone** at first unlock. On an unlocked phone, hold Power or press Meta+Space to ask a question over the current app. The prompt starts without a screenshot until you enable screen access. Choose a linked project explicitly when the work belongs on a computer.

The [MVP plan](PLAN.md) has two acceptance paths.

1. **Daily driver and T3 hub.** Send selected context to a new or existing thread, open a terminal in the same private project, and let the agent operate the phone with a temporary grant. Local threads and tools must work without a paired computer. A model turn can still require internet access and provider sign-in.
2. **App integration testing.** A PC development thread sends a build and test request. The phone runs the test and returns scoped evidence to that thread. After a fix, the same task records a second build and a verified rerun without manual forwarding.

**Working.** Both the baseline and assistant images passed [two clean boots](tools/emulator/README.md), Home, Settings, Jelly, reboot and snapshot restore with test provisioning. The role-assigned assistant opened from Home, Settings and Jelly.

**Local T3 on x86_64.** The [on-device T3 service](tools/local-agent/README.md) starts after owner unlock. Open [**T3 Code**](apps/JesusAssistant/README.md) for a full conversation. It uses the signed native client when available. To open the bundled T3 Code web client directly, touch and hold **T3 Code** and choose **Settings → Advanced → Web client**. Ask questions or request [a phone action](apps/PhoneAgent/README.md) in the same local conversation. Long-press the icon for setup and diagnostics. The local server and client ship together. A network-isolated test guest sent a message through the composer and received a scripted provider reply. This is an unofficial development integration for a private emulator.

**Experimental.** The [live linked lab](tools/emulator/live-t3.md) delivered synthetic context and a follow-up through an authenticated host. The emulator work also exercises local Linux processes and phone tools. A host-driven test or a scripted model response proves only the steps it actually runs.

**Planned acceptance.** Verify authenticated cloud turns from the phone, a shared terminal, and the complete two-way app test on the integrated image before hardware work.

## Working with the source

This Git repository contains the Android Repo manifest. Cloning it is enough to edit the project definition and roadmap. The platform source lives in a separate workspace managed by [Repo](https://source.android.com/docs/setup/reference/repo).

- `main` is the development branch and the source for emulator builds. Open feature and fix PRs against `main` in this fork.
- `prod` is the source for OnePlus OTAs. Promote tested changes from `main` with a [release PR](tools/ota/README.md#promote-a-release). Merging alone does not publish or install an update.
- `jesus-24.0` remains available for older checkouts. Switch to the appropriate branch below when preparing a new build.
- `lineage-24.0` preserves the initial upstream branch. Track subsequent changes from [LineageOS/android](https://github.com/LineageOS/android) and review them before integration.
- [Upstream notes](UPSTREAM.mkdn) describe the original platform. Use the JesusOS URL below for this project.

### Initialize a platform workspace

Start with the default manifest on an x86_64 Linux host with KVM. Follow the [upstream host setup instructions](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/build/) for build packages. Use an empty directory on an SSD separate from this Git checkout. Plan for 64 GB RAM and about 500 GiB free for one target including cache and headroom.

```sh
repo init -u https://github.com/Technet99m/JesusOS.git -b main --git-lfs --no-clone-bundle --depth=1
repo list -a -p | grep -E '^(device/generic/goldfish|prebuilts/android-emulator|vendor/lineage)$'
```

Check that all three paths appear. The next command downloads the Android source tree and can take hours.

```sh
repo sync -c -j4 --no-tags --retry-fetches=2
```

This uses a shallow checkout. Rerun the same sync after a transient failure to reuse completed downloads. Wait for a successful exit and inspect `repo status` before building. If a WebView APK is still a Git LFS pointer, resolve the LFS download before continuing.

### Build and test the phone

Start in a fresh Bash shell at the root of the synced platform. Set the paths to this manifest checkout and a private evidence directory outside both trees. Put Repo on `PATH`. Use a single build at a time and choose a job count that leaves capacity for other work.

```bash
manifest=/path/to/JesusOS
evidence=/path/to/private/evidence
JOBS=4 "$manifest/tools/platform/build-phone.sh" "$evidence"
```

The script saves the manifest commit and project revisions, selects `lineage_sdk_phone_x86_64` in userdebug mode with `breakfast`, checks the build graph and runs `m`. Each attempt has a separate log. A successful run records the product output path, fingerprint, QEMU image hashes and the presence or inventory of any local product additions. The resolved manifest records Git commits only. Keep a separate record of any local patches. Rerun the same command to reuse incremental outputs.

Use the output path from the second line of the run’s `target` file. The example assumes the standard output directory. Put Android SDK Platform-Tools on `PATH` if the build did not supply `adb`.

```bash
run="$evidence/phone-REPLACE_WITH_BUILD_RUN"
export ANDROID_PRODUCT_OUT="$(sed -n '2p' "$run/target")"
export PATH="$PWD/prebuilts/android-emulator/linux-x86_64:$PWD/out/host/linux-x86/bin:$PATH"
emulator -accel-check
bun "$manifest/tools/emulator/smoke.ts" --kind lineage --out "$evidence" --checksums "$run/images.sha256" --provision --restore-snapshot
```

`--provision` skips first-run setup on disposable emulator data. See the [smoke test guide](tools/emulator/README.md) for the exact checks, reset, diagnostics and separate stock SDK mode. For app tests, build the [three fixture APKs](apps/FixtureTests/README.md) into one private directory and add `--fixtures "$out"` to the smoke command. The APKs are installed after the last reboot. They stay out of the system image.

After the baseline passes, [prepare the local runtime](tools/local-agent/README.md), [stage the product](tools/platform/product.md), rebuild and run the isolated `--this-phone` check. Use the separate `--panel` checks for the local draft panel. The unprivileged system app keeps drafts on this phone and supports a one-time local clock request. The panel also lets you preview explicitly shared text before creating a new thread with a read-only quote and a separate instruction field.

The following optional suites stay outside the product image. Use a fresh emulator for each suite and keep all generated files private.

| Suite                                                        | What it checks                                                                                                                           |
| ------------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------- |
| [Linked requests](apps/LinkedTests/README.md)                | A synthetic host drops both launch and follow-up replies. Three Android processes recover one thread with one delivered follow-up.       |
| [Phone Use](apps/PhoneUse/README.md)                         | A signed test app controls one simulated feedback form, with explicit consent, cancellation and separate submission approval.            |
| [WireGuard profiles](networking/wireguard/Manager/README.md) | The test app imports synthetic configurations, encrypts them and exercises simulated start, restart and stop controls.                   |
| [Live WireGuard lab](networking/wireguard/Live/README.md)    | One Android VPN service runs four independent tunnels on x86_64. App probes check dual-stack traffic during individual restarts.         |
| [WireGuard networking](networking/wireguard/README.md)       | A userdebug guest helper sets up two kernel interfaces for an ordinary app UID. The probe checks HTTP and direct DNS over IPv4 and IPv6. |

Run `bun test tools` for host tests with simulated command-line tools. Keep credentials, proprietary files, signing keys, logs, screenshots and build outputs outside this public repository.

### OnePlus 8 Pro

**JesusOS updates and help.** Signed builds are distributed privately. Use **Settings → System → System updates** for builds offered to your phone. If an upgrade is blocked or a download is missing, ask the person who supplied your build for the matching package and upgrade instructions. Packages from other distributions can have different signing keys.

Report problems privately to the same contact. Include the JesusOS version from **About phone** and steps to reproduce the problem. For a correction to Dialer's helpline directory, include the country, organization and a public source for the correction. Leave out personal phone numbers, call history and device identifiers.

After the [emulator acceptance tests](PLAN.md#oneplus-8-pro-sign-off), select the device manifest below and repeat the sync. It includes the same platform plus the device tree, shared hardware and kernel. Follow the [device build guide](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/build/) for vendor extraction and hardware builds.

```sh
repo init -u https://github.com/Technet99m/JesusOS.git -b prod -m instantnoodlep.xml --git-lfs --no-clone-bundle
repo list -a -p | grep -E '^(device/oneplus/|hardware/(oneplus|oplus)$|kernel/oneplus/)'
```
