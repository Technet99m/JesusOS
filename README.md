# JesusOS

JesusOS is an independent Android project based on [LineageOS 24.0](https://github.com/LineageOS/android/tree/lineage-24.0) (Android 17). Development starts in the **x86_64 Android Emulator**. The OnePlus 8 Pro (`instantnoodlep`) is the first physical target.

Hold a button in the browser and say **“Follow up on this comment.”** The main agent should identify the comment, start a thread on **This phone** or a linked machine and show progress without taking you away from the page.

The [MVP plan](PLAN.md) pairs system-wide voice and text invocation with three capabilities.

- [Built-in T3 Code](PLAN.md#1-t3-code) for starting and continuing threads locally or on linked machines. Phone-hosted threads use remote model inference and work without a connected computer.
- [Diagnostic sharing](PLAN.md#2-diagnostic-sharing) for sending selected, redacted logs directly to a development agent on the render farm.
- [Phone Use](PLAN.md#3-phone-use) for seeing and operating the phone UI under user control.

**Status:** Manifest and roadmap. No custom image has been built or tested yet. The [first milestone](PLAN.md#emulator-first) is a repeatable virtual boot. All three workflows must pass in the integrated emulator image before we flash hardware.

## Working with the source

This Git repository contains the Android Repo manifest. Cloning it is enough to edit the project definition and roadmap. The platform source lives in a separate workspace managed by [Repo](https://source.android.com/docs/setup/reference/repo).

- `jesus-24.0` is the JesusOS development base. Open pull requests against this branch in this fork.
- `lineage-24.0` preserves the initial upstream branch. Track subsequent changes from [LineageOS/android](https://github.com/LineageOS/android) and review them before integration.
- [Upstream notes](UPSTREAM.mkdn) describe LineageOS itself. Use the JesusOS URL below for this project.

### Initialize a platform workspace

Start with the default manifest on an x86_64 Linux host with KVM. Follow the [LineageOS host setup instructions](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/build/) for build packages. Use an empty directory on an SSD separate from this Git checkout. Plan for 64 GB RAM and about 500 GiB free for one target including cache and headroom.

```sh
repo init -u https://github.com/Technet99m/JesusOS.git -b jesus-24.0 --git-lfs --no-clone-bundle
repo list -a -p | grep -E '^(device/generic/goldfish|prebuilts/android-emulator|vendor/lineage)$'
```

Check that all three paths appear. The next command downloads the Android source tree and can take hours.

```sh
repo sync -c -j4 --fail-fast
```

Continue with the [emulator checklist](PLAN.md#emulator-first). Keep credentials, proprietary files, signing keys and build outputs outside this public repository.

### OnePlus 8 Pro

After the [emulator acceptance tests](PLAN.md#oneplus-8-pro-sign-off), select the device manifest below and repeat the sync. It includes the same platform plus the device tree, shared hardware and kernel. Follow the [device build guide](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/build/) for vendor extraction and hardware builds.

```sh
repo init -u https://github.com/Technet99m/JesusOS.git -b jesus-24.0 -m instantnoodlep.xml --git-lfs --no-clone-bundle
repo list -a -p | grep -E '^(device/oneplus/|hardware/(oneplus|oplus)$|kernel/oneplus/)'
```
