# JesusOS

JesusOS is an independent Android project based on [LineageOS 24.0](https://github.com/LineageOS/android/tree/lineage-24.0) (Android 17). Development starts in the **x86_64 Android Emulator**. The OnePlus 8 Pro (`instantnoodlep`) is the first physical target.

Hold a button in the browser and say **“Follow up on this comment.”** The main agent should identify the comment, start a thread on **This phone** or a linked machine and show progress without taking you away from the page.

The [MVP plan](PLAN.md) pairs system-wide voice and text invocation with three capabilities.

- [Built-in T3 Code](PLAN.md#1-t3-code) for starting and continuing threads locally or on linked machines. Phone-hosted threads use remote model inference and work without a connected computer.
- [Diagnostic sharing](PLAN.md#2-diagnostic-sharing) for sending selected, redacted logs directly to a development agent on the render farm.
- [Phone Use](PLAN.md#3-phone-use) for seeing and operating the phone UI under user control.

**Status** — Both the unmodified phone and the image with the built-in assistant passed [two clean boots](tools/emulator/README.md) with test provisioning, Home, Settings, a local page in Jelly, reboot and snapshot restore. On the integrated image, the panel opened from Home, Settings and Jelly after assigning the assistant role. In a separate [live T3 lab](tools/emulator/live-t3.md), the built-in assistant sent a selected synthetic comment to a real thread through the authenticated host CLI and displayed both the model reply and a same-thread follow-up. A second live trial identified the random color order in an approved crop of an Android assistant screenshot from Jelly. The lab accepts only fixed synthetic requests. General linked access, phone-hosted inference sessions, speech input and full device control remain open. All three workflows must pass in the integrated emulator before hardware testing.

## Working with the source

This Git repository contains the Android Repo manifest. Cloning it is enough to edit the project definition and roadmap. The platform source lives in a separate workspace managed by [Repo](https://source.android.com/docs/setup/reference/repo).

- `jesus-24.0` is the JesusOS development base. Open pull requests against this branch in this fork.
- `lineage-24.0` preserves the initial upstream branch. Track subsequent changes from [LineageOS/android](https://github.com/LineageOS/android) and review them before integration.
- [Upstream notes](UPSTREAM.mkdn) describe LineageOS itself. Use the JesusOS URL below for this project.

### Initialize a platform workspace

Start with the default manifest on an x86_64 Linux host with KVM. Follow the [LineageOS host setup instructions](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/build/) for build packages. Use an empty directory on an SSD separate from this Git checkout. Plan for 64 GB RAM and about 500 GiB free for one target including cache and headroom.

```sh
repo init -u https://github.com/Technet99m/JesusOS.git -b jesus-24.0 --git-lfs --no-clone-bundle --depth=1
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

After the baseline passes, [stage the local assistant](tools/platform/product.md), rebuild and use the `--panel` checks. The unprivileged system app keeps drafts on this phone and supports a one-time local clock request. It has no model or remote connection. The panel also lets you preview explicitly shared text before creating a new thread with a read-only quote and a separate instruction field.

The following optional suites stay outside the product image. Use a fresh emulator for each suite and keep all generated files private.

| Suite                                                        | What it checks                                                                                                                           |
| ------------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------- |
| [Linked requests](apps/LinkedTests/README.md)                | A synthetic host drops both launch and follow-up replies. Three Android processes recover one thread with one delivered follow-up.       |
| [Phone Use](apps/PhoneUse/README.md)                         | A signed test app controls one simulated feedback form, with explicit consent, cancellation and separate submission approval.            |
| [WireGuard profiles](networking/wireguard/Manager/README.md) | The test app imports synthetic configurations, encrypts them and exercises simulated start, restart and stop controls.                   |
| [WireGuard networking](networking/wireguard/README.md)       | A userdebug guest helper sets up two kernel interfaces for an ordinary app UID. The probe checks HTTP and direct DNS over IPv4 and IPv6. |

Run `bun test tools` for host tests with simulated command-line tools. Keep credentials, proprietary files, signing keys, logs, screenshots and build outputs outside this public repository.

### OnePlus 8 Pro

After the [emulator acceptance tests](PLAN.md#oneplus-8-pro-sign-off), select the device manifest below and repeat the sync. It includes the same platform plus the device tree, shared hardware and kernel. Follow the [device build guide](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/build/) for vendor extraction and hardware builds.

```sh
repo init -u https://github.com/Technet99m/JesusOS.git -b jesus-24.0 -m instantnoodlep.xml --git-lfs --no-clone-bundle
repo list -a -p | grep -E '^(device/oneplus/|hardware/(oneplus|oplus)$|kernel/oneplus/)'
```
