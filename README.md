# JesusOS

JesusOS is an independent Android project based on [LineageOS 24.0](https://github.com/LineageOS/android/tree/lineage-24.0) (Android 17). The first device is the **OnePlus 8 Pro** (`instantnoodlep`).

The goal is an assistant you can invoke anywhere on the phone. The phone runs the agent loop, stores threads and executes Android actions. A remote model receives only the context authorized for the task. The first demo will turn a selected message into a calendar event after you confirm the details.

**Status:** Manifest and [development plan](PLAN.md). No custom image has been built or tested yet. The first build should boot unmodified LineageOS before we add the agent.

## Working with the source

This Git repository contains the Android Repo manifest. Cloning it is enough to edit the project definition and roadmap. The platform source lives in a separate workspace managed by [Repo](https://source.android.com/docs/setup/reference/repo).

- `jesus-24.0` is the JesusOS development base. Open pull requests against this branch in this fork.
- `lineage-24.0` preserves the initial upstream branch. Track subsequent changes from [LineageOS/android](https://github.com/LineageOS/android) and review them before integration.
- [Upstream notes](UPSTREAM.mkdn) describe LineageOS itself. Use the JesusOS URL below for this project.

### Initialize a platform workspace

Use `instantnoodlep.xml` to fetch the OnePlus 8 Pro device tree, shared hardware and kernel during the initial sync. It includes the upstream platform manifest. Omit `-m instantnoodlep.xml` for the generic LineageOS project set.

Follow the [OnePlus 8 Pro build guide](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/build/) for host dependencies. Use an empty directory on a Linux SSD filesystem separate from this Git checkout. Plan for 64 GB RAM and about 500 GiB of free storage for one target including cache and headroom.

```sh
repo init -u https://github.com/Technet99m/JesusOS.git -b jesus-24.0 -m instantnoodlep.xml --git-lfs --no-clone-bundle
repo list -a -p | grep -E "^(device/oneplus/|hardware/(oneplus|oplus)$|kernel/oneplus/)"
```

Initialization fetches the manifest and Repo tool. Check that the list includes both device directories, both hardware directories and the SM8250 kernel. The next command downloads the Android source tree and can take hours.

```sh
repo sync -c -j4 --fail-fast
```

After sync, use the device guide to prepare the target and extract the matching proprietary files. Keep those files, credentials, signing keys and build outputs outside this public repository. See [the baseline checklist](PLAN.md#1-boot-the-baseline) before building or installing anything.
