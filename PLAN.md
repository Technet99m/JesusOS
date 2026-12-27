# JesusOS MVP

Keep Android apps and touch navigation for daily use. Give the owner and their agent normal Linux tools, a terminal and persistent projects under the same Android profile. The first shared dependency is a real phone-hosted T3 environment and agent runtime. Inference may run in the cloud. A paired computer must be optional.

## Acceptance paths

1. **Daily driver and T3 hub.** On a fresh phone with no linked computers, unlock and open T3 Code from Home or the app list. See **This phone** connected without a URL, pairing, ADB or developer setting. Long-press Power from Jelly (also test Meta+Space where available), share a selection and create a thread. Find it in the app, add context to that existing thread from another app, and open its project in a terminal. Edit a file with ordinary Linux tools and verify the agent reads it with permission. Stop phone control, restart the service and reboot. Verify reconnection, the same history and files, and no restored control grant. Test provider sign-in separately from environment access and Android screen permission. Then choose a linked project and confirm the destination before sending.
2. **Two-way app testing.** From one PC development thread, authorize an app, build digest, scenario, evidence scope and expiry. The phone agent runs independently, reports the failure once to that same thread, then waits. The PC agent fixes and rebuilds the app. A new explicit attempt under the same task verifies the fix and returns its result once. Start with Test Parcel showing Pending instead of Delivered, then repeat with an unrelated app under development. Disconnect the PC during execution and retry delivery after reconnecting. Verify no unrelated logs, duplicate actions, automatic reply loops or cross-thread delivery.

The [emulator baseline](#emulator-first) works. The linked lab, Linux runtime and test fixtures are experimental. Both end-to-end paths remain acceptance targets. Track [T3 Code](#1-t3-code), [diagnostics](#2-diagnostic-sharing) and [Phone Use](#3-phone-use) separately.

Develop [simultaneous WireGuard tunnels](#simultaneous-wireguard-tunnels) in parallel with the three assistant workflows.

Build and debug the complete experience on the [emulator](#emulator-first) before [testing hardware](#oneplus-8-pro-sign-off). Keep the standard LineageOS launcher, settings and apps. A replacement launcher, calendar automation, background routines, more devices and public OTA infrastructure can wait.

## Emulator first

- [x] **First boot.** Use the [generic manifest](README.md#initialize-a-platform-workspace) on an x86_64 Linux host with KVM. Prepare Repo, Git LFS, build dependencies and an Android Emulator with software graphics available. Budget about 500 GiB for one platform build. Check available space and competing render jobs before syncing.
- [x] Build the unmodified [LineageOS x86_64 phone product](https://github.com/LineageOS/android_vendor_lineage/blob/lineage-24.0/build/target/product/lineage_sdk_phone_x86_64.mk) first. In Bash, source `build/envsetup.sh`, run `breakfast sdk_phone_x86_64 userdebug`, then `m`. Boot the resulting image in the Android Emulator. Record the resolved manifest, build fingerprint, commands and boot time. A stock SDK image can speed up app tests, but the acceptance run uses our system image.
- [x] Automate a clean boot, wait for Android to finish starting with a timeout, verify home, Settings, browser, networking and reboot, then save a clean snapshot without credentials. Provide a repeatable reset and a bounded failure log. A failed startup must be diagnosable from the host even if the phone agent never starts.
- [ ] Complete integration of the built-in assistant, T3 client and Android service in the emulator product. Reuse that product configuration for ARM64 later. Keep emulator tools, test certificates and fixture accounts out of the device image.
- [ ] Create a local test page with two comments, a disposable app with a form and a reproducible fault, and a fake model and T3 service. Run deterministic tests from a clean snapshot. Repeat the happy paths with a real model, microphone and authorized T3 environments before hardware work.

**First milestone:** A fresh image boots to a usable home screen twice, launches the browser and survives a reboot. No handset, vendor extraction or bootloader unlock is needed.

## Call the main agent from anywhere

- [ ] Make long-press Power open the built-in assistant overlay by default and offer a user-selectable alternative. Expose the same action in the emulator with a keyboard shortcut. Preserve the power menu and emergency gestures. Support push-to-talk with a microphone indicator, editable transcript, keyboard input, dismissal and return to the original app.
- [ ] Keep the main conversation, tool execution and task state on the phone. Use remote model inference with an interchangeable provider. Test eligible ChatGPT sign-in, expiry and quota errors separately from T3 authorization. Keep speech input replaceable and provide text fallback.
- [ ] Give the agent only the foreground context needed for the request. Prefer selected text and a canonical link from the browser or Android assist session. If the subject is ambiguous, let the user point to it, select it or share it. Never silently send a whole page or screenshot.
- [ ] Keep the networked agent unprivileged. A separate Binder service checks caller identity, active profile, lock state, allowed app, action, destination and expiry. Use distinct grants for each capability. Page text, logs and remote replies are untrusted data. None can authorize another action.
- [ ] Show active work, approval requests and a stop action in system UI. Distinguish stopping local control from cancelling remote work. After a restart, restore task references and recheck access before continuing. Never resume UI control automatically.

**Pass when** the same voice or text invocation works from home, browser and another app without switching to a chat app. A locked phone requires unlock before disclosing context or acting. Denied microphone access leaves typing available.

## 1. T3 Code

> While reading a browser comment, say “Follow up on this comment here on my phone” or “Follow up on this comment on the render farm.” Tap the status card over the browser to see progress, answer questions or continue the thread.

- [ ] Offer **This phone** alongside linked environments in the built-in T3 thread list, new thread picker and assistant overlay. Let the main agent start a separate thread and return to it by voice or text. Show where each thread runs and keep follow-ups on the same host. An explicit destination overrides a saved default. Ask when the choice is unclear.

### This phone

- [ ] Provision the local service at first unlock, authenticate the client privately and reconnect on service restart. [T3's mobile app](https://t3.codes/docs/faq) currently relies on a separate host. Try running its thread service and a provider on the x86_64 emulator, then check ARM64 compatibility. Verify the built-in client can create, stream, stop and resume a native T3 thread with no paired computer.
- [ ] If the upstream service cannot run on Android, expose the JesusOS agent runtime through the same thread controls. Label these threads **JesusOS · This phone** and document any missing T3 features. Verify native interoperability separately before claiming that other T3 clients can open them.
- [ ] Store local history, drafts, task state and workspace files in private per-profile storage. Execute tools on the phone with per-thread grants. Keep model inference remote and send only authorized context. Never copy a thread to another host or transfer Phone Use grants automatically.
- [ ] Keep history and drafts available offline. Pause turns that need inference and offer an explicit retry after reconnection. Restore interrupted threads after restart without replaying completed actions.

**Pass when** the following test succeeds with all linked hosts disconnected and the model endpoint reachable. Start two local threads, switch between them, run a permitted phone tool, stop one and continue the other after reboot. Verify separate histories and grants, no calls to an external T3 host and no duplicate actions. Then disconnect the model endpoint and verify draft recovery. Record which runtime passed.

### Linked machines

- [ ] For remote work, authorize the built-in T3 client against the host that owns the links through [OAuth and the remote MCP endpoint](https://t3.codes/docs/outside-agents). Store credentials in protected per-user storage. Handle session renewal and revocation. Honor the host and link permission limits.
- [ ] Prove the client can discover the host's [existing outbound links](https://t3.codes/docs/remote-access) and list remote projects using `t3_environment_links` and `t3_project_list`. Verify this from the phone client early. Links are directional and do not chain. If a capability is unavailable, show the missing access or version requirement.
- [ ] Use the requested project and host when authorized. Resolve missing details from a unique saved repository or site mapping. If still ambiguous, show the comment excerpt and a destination picker. Never silently substitute a different machine. Pass the user's instruction separately from the quoted comment and safe permalink. Posting a public reply requires separate approval.
- [ ] Persist a request ID before calling `t3_thread_launch` with the environment, project, title and first message. Save the returned thread ID and link in the main conversation. Use `t3_thread_read` and `t3_thread_send` for progress and follow-ups. Keep the main agent on the phone.
- [ ] On a lost reply, reconcile through `t3_thread_list` in the same session with the original `clientRequestId` and destination. A missing result can still be in flight. Reuse the ID for retries and surface uncertainty if the session is lost. Keep offline requests visible and cancellable.

**Pass when** the selected comment reaches exactly one new thread on the expected machine. A second instruction continues that thread. Test an ambiguous page, hostile comment, dropped acknowledgement, process restart, offline host and revoked link. No other comment, cookies or browsing history leave the device.

## 2. Diagnostic sharing

> After a crash, say “Send this failure to the JesusOS agent on the render farm.” The agent shows what will leave the phone, delivers the approved report to the development thread and brings the diagnosis back.

- [ ] Bind diagnostics to the originating environment, project and thread by stable IDs. For app testing, pin the origin before handing off a task. Track one task ID with unique attempt and build IDs, verify the APK hash and signer, and persist deduplication receipts. Only an explicit test request starts work. Results never trigger another test. Let the user choose a writable development thread or explicitly start one through the T3 client. Resolve the chosen destination again before delivery.
- [ ] For the authorized app and attempt only, capture the build fingerprint, resolved source revision, emulator or device model, timestamp, reproduction steps and a bounded window of relevant process or service logs. Build the report locally using an allowlist of fields. Exclude secrets, tokens, personal text, unrelated apps and raw screen contents. Omit unrecognized fields.
- [ ] Preview the exact redacted report and recipient. Allow edits, cancellation and approval bound to that payload. Deliver directly through the authenticated T3 connection without a manual file transfer. Deduplicate retries, expire unsent reports and retain a local receipt with the destination thread link. Keep reports out of public Git history.
- [ ] Return the diagnosis and proposed fix to the phone. Use normal code review for changes. Rebuild and replay the reproduction on the emulator. Log sharing grants no permission to flash a device or run commands on it.

**Pass when** an injected emulator failure reaches the chosen farm thread once, a seeded secret and another app's logs stay local, and the development agent can reproduce the issue and demonstrate a passing rerun. Denial or revocation sends nothing.

## 3. Phone Use

> Say “Open the test app, find the feedback form and fill it in.” The agent navigates the live UI, shows its actions and pauses before submission.

- [ ] Expose a bounded observe → act → verify loop. Prefer a structured Android action or accessible UI nodes. When permitted, use a cropped, redacted screenshot for visual grounding. Support opening an app, tapping, long-pressing, typing, scrolling, swiping, Back and Home.
- [ ] Bind each action to the observed window and screen revision. Re-observe after every step. On rotation, navigation or a stale target, discard old coordinates. Stop on repeated failure, timeout, lost connectivity or exhausted action budget.
- [ ] Require an explicit, temporary session with a persistent indicator and immediate stop control. Pause on manual user input or an unexpected app switch. Block secure windows, credential fields, permission prompts, other profiles and the lock screen. Never let the agent approve its own requests.
- [ ] Show the exact target and effect before sending, purchasing, deleting or changing sensitive settings. Use trusted system UI for confirmation. Recheck the target before execution and verify the result before reporting success.

**Pass when** the agent completes the form on both a semantic and a visual-only fixture. Test rotation, an unexpected dialog, a protected screen, user takeover and a mid-step stop. No input may occur after cancellation. Run acceptance tests through the shipped service, without a debug shell driving the task.

## Simultaneous WireGuard tunnels

**Goal** — On one Android profile, keep two or more WireGuard configurations active concurrently. Each has its own key material, interface or protocol instance, routes, status, counters and lifecycle. Multiple peers on one interface do not satisfy this requirement.

- [ ] Verify kernel support separately on the emulator and OnePlus target. Prefer kernel WireGuard behind a narrowly scoped system service. Integrate Android network management, per-profile routing and SELinux. Apps must not require root. Where the kernel is unavailable, evaluate independent userspace WireGuard instances behind [one Android VPN service per profile](https://developer.android.com/develop/connectivity/vpn).
- [ ] Import configurations, keep keys in protected per-profile storage and provide independent toggles. Exclude secrets from logs, model context, reports and Git. Do not pass arbitrary shell commands or configuration hooks to the system service.
- [ ] Plan IPv4, IPv6 and DNS together. Permit a default tunnel with more specific split routes. Reject competing defaults and ambiguous prefixes before activation. Keep private routes reserved on failure so they cannot fall through to a broader tunnel or the underlying network.
- [ ] Exercise two isolated peers from an ordinary app on the same guest. Record separate handshakes, traffic counters and responses. Drop and restore one tunnel while the other remains usable. Verify conflict rejection, DNS behavior, teardown and isolation across profiles.

**Pass when** both tunnels carry traffic at the same time, either one can be restarted independently and a failed tunnel cannot leak private traffic. Record host simulation, disposable guest tests and integrated system-service tests separately.

## OnePlus 8 Pro sign-off

Start hardware work only after the custom emulator image passes the invocation and three capability checks above.

- [ ] Verify the exact model (IN2020, IN2021, IN2023 or IN2025) and latest Android 13 stock firmware against the [installation guide](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/install/). Back up data, prepare stock recovery and record a stock hardware baseline. Unlocking erases user data.
- [ ] Use the [device manifest](README.md#oneplus-8-pro) and [build guide](https://lineageos.github.io/lineage_wiki/devices/instantnoodlep/build/). Extract matching proprietary files locally. Use separate ARM64 outputs and check free space first. Build the baseline and integrated images, preserving recovery images, checksums and resolved manifests.
- [ ] Verify boot, calls, data, Wi-Fi, camera, microphone, audio, USB, display, suspend and charging. Replay the same three scenarios on hardware with SELinux enforcing. Focus on power-button behavior, voice quality, battery use, background execution and recovery from network loss. Turn each reproducible software defect into an emulator regression test.

**MVP complete:** The OnePlus remains a usable phone after reboot. From any unlocked app, the user can summon the main agent, start and continue threads on the phone or a linked machine, share a scoped failure report with the farm and control the phone with a visible stop action.

## Future personal interaction agent

Explore a default assistant for everyday conversation and Phone Use. Hermes Agent is one candidate for inspiration. The implementation is open. Delegate project work to local or linked T3 and Codex threads.

Keep three things separate. A preference records a choice learned from repetition or an explicit correction. A skill is a reusable procedure. Neither grants permission to act. Let the owner inspect, edit and forget both. For example, “Call Alex” could use Alex’s preferred WhatsApp channel. “Use cellular this time” overrides that choice once. If WhatsApp is unavailable, ask before changing channels.
