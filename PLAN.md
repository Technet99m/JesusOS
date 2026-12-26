# JesusOS development plan

**First milestone:** Boot a reproducible baseline on a spare OnePlus 8 Pro. In parallel, prove a single useful agent workflow in an ordinary Android app. Keep the agent independent of both the phone model and the model provider.

## 1. Boot the baseline

- [ ] Check the model against IN2020, IN2021, IN2023 or IN2025. Record the stock firmware version and verify calls, Wi-Fi, camera and USB. Confirm the latest Android 13 stock firmware requirement against the [device installation guide](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/install/).
- [ ] Prepare an isolated Linux build workspace with Git LFS, Repo and the [host packages](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/build/). Start with a 50 GiB compiler cache. Check disk space before each sync and avoid competing with active render jobs.
- [ ] Sync the [JesusOS manifest](README.md#initialize-a-platform-workspace). Verify the device, shared hardware and kernel paths. Source `build/envsetup.sh` in Bash and run `breakfast instantnoodlep`.
- [ ] Extract proprietary files locally from a matching LineageOS 24.0 installable ZIP or test phone following the device guide. If vendor makefiles are missing, repeat breakfast after extraction.
- [ ] Run `brunch instantnoodlep`. Save the installer, required recovery images, SHA-256 checksums, blob source version and the output of `repo manifest -r` together. Branch references move, so preserve resolved revisions for each build.
- [ ] Back up the test phone and prepare a stock recovery path. Unlocking erases user data. Follow the device guide with matching images and verify boot, reboot, USB debugging, Wi-Fi, audio, camera, suspend and charging. Record any differences from stock.

**Exit test:** A second checkout at the recorded revisions builds successfully, and the first image passes the hardware checks before any framework changes.

## 2. Prove one task end to end

- [ ] Build an installable Kotlin app with an Android share target. Start with a fake model and a test calendar so this can run on stock Android.
- [ ] Accept a shared message such as “Lunch with Sam tomorrow at noon.” Resolve the local date and time zone, ask about ambiguous fields and show the proposed calendar, title, time and duration.
- [ ] Keep the agent loop, tool registry and thread state on the phone. Verify a remote provider with structured tool calls. Test ChatGPT plan sign-in separately with an eligible account, including revocation and quota exhaustion. Keep provider credentials out of scripts and logs.
- [ ] Request calendar access only when needed. Bind the approval to the exact event, expire it on edits or cancellation, and handle a retry after process death without creating duplicate events.

**Exit test:** One approval creates exactly one event. Denying access, going offline or rejecting the preview leaves the calendar unchanged. No unrelated message content leaves the device.

## 3. Integrate with Android

- [ ] Add assistant invocation and a cancellable task view. Persist pending work locally and resume safely after a reboot. Start with public Android APIs and document which tasks require additional system permissions.
- [ ] Keep the networked agent unprivileged. For missing capabilities, expose narrowly scoped operations through a separate Android service using Binder and AIDL. Check caller identity, user profile, lock state and per-action consent in the service.
- [ ] Integrate the app and service through product configuration. Fork individual upstream projects only when required and register those forks in the manifest. Keep device-specific changes separate from shared agent code.
- [ ] Add opt-in notification access and drafts for supported reply actions. Require confirmation of the destination and exact text before sending. Add a local activity log, permission revocation and a stop control.

**Exit test:** A malicious instruction in a message cannot grant permissions or send data. Test an unauthorized caller, a locked screen, stale approvals, revoked access and cross-profile requests with SELinux enforcing.

## 4. Make updates dependable

- [ ] Review upstream security changes regularly. Run app tests, affected platform tests and the device smoke suite for each candidate.
- [ ] Establish protected release keys, encrypted backups and a recovery procedure. Test signed updates between two builds on the spare phone. Keep development and release credentials separate.
- [ ] Verify data retention, interrupted update recovery and rejection of invalid packages before publishing images. Document firmware support limits for the OnePlus.
- [ ] Consider a Pixel 8a on the same LineageOS base once the OnePlus workflow is repeatable. Reuse the shared agent tests and budget a separate build output directory.

**Exit test:** The test phone takes a signed update with its local data intact, and recovery has been exercised on real hardware.
