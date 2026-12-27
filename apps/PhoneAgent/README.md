# Phone Use on a development phone

Phone Use lets a model operate supported apps through Android accessibility. The [Feedback Lab demo](../PhoneUse/README.md) remains a separate regression fixture.

Open **Agents** on the unlocked English userdebug phone. Sign in once with a test account. Ask questions and request actions in the same local T3 conversation. The model decides when it needs the phone. Use synthetic data only.

For tasks in apps, long-press **Agents**, open **Settings** → **Phone access** and review the warning. Turn it on and enable **Phone Use** in Android Accessibility settings. These permissions are independent of sign-in.

- Ask “Which apps can you use?” to list available apps without opening one or reading a screen. All supported apps are available by default. Exclude individual apps under **Phone access** → **Manage app access**.
- Ask “Open Clock” or [try adding a test contact](../ContactVerificationTests/README.md). Leave the local T3 conversation in front. The model chooses one app for this run without another prompt. Other local threads can also request access while the chat is visible. The requesting conversation can retain app text and window images.
- Tap **Stop** to end a run. After a task finishes or stops in the selected app, **Back to chat** brings the open conversation forward. It cannot switch threads. If Android closed the client or the gateway changed, reopen the conversation from history.
- For isolated development tests only, launch `org.jesusos.phoneagent/.MainActivity` explicitly. Its **Start** button runs a separate session with the same on-device sign-in. No desktop relay is required.

The controller discovers up to 200 launcher apps. It excludes protected packages such as credential providers, installers and the launcher. The lab variant keeps its short fixture list. Android permission dialogs, unexpected windows and private fields stop automation. The floating accessibility button can stay on. Its area is masked. Move it if it covers a control you need. Handle any Android permission prompts yourself and check for partial changes before asking again. Sending, account operations, purchases and deletion are unsupported. Label checks are best effort, not a security boundary. Never use personal data or accounts in target apps.

## Dark theme

The exact request “Turn on dark theme” grants access to a single setting on the English development image. The model can launch top-level Settings, scroll a visible list, open the Display row and tap the Dark theme switch once if it is off. It receives a limited vocabulary of headings, controls and switch state. Summaries, window titles and images stay on the phone. The phone verifies the visible switch and the applied configuration before reporting success. A matching state needs no tap.

The built-in, same-signer assistant can call `content://org.jesusos.phoneagent.tasks` while the owner is unlocked and agent mode and the accessibility service are on. Pass a fresh lowercase UUID as the argument to `start` and a bundle with only the string `task`. Keep the assistant in front until the model launches Settings. Start a fresh restricted tool process only on `state=accepted`. A duplicate UUID cannot start again, including after process death. Call `status` or `cancel` with the UUID and no extras. The controller retains the last 256 outcomes and a private record of claimed UUIDs until app data is cleared. A lost task is marked failed on restart.

The launcher runs `/product/bin/jos/phone-mcp --android --task-stdin` for that turn and exposes only the three phone tools. The launcher supplies the task UUID independently of model arguments. Every observation and action is checked against that grant. A later task or a manual session returns `stale`. The private input pipe starts with the 36-byte grant, followed by MCP messages.

## Session

- The user authorizes a single task. The progress bar shows each action. Tap **Stop**, touch the app or press a hardware key to take over. The assistant can also revoke access. Stopping does not undo completed actions.
- Each decision has a fresh ID and a 60-second deadline. The run ends after five minutes, 24 decisions in ordinary apps (16 in the restricted fixtures and Settings) or two actions without a visible change. Loss of window focus while deciding, unexpected display configuration changes, a locked phone and unexpected windows end the run.
- Android checks the active window, visible tree and available actions again before dispatch. It refuses sensitive fields and requires a successful window capture even for semantic input. The capture excludes other windows, masks system bars and the keyboard, and strips metadata. Gestures require identical pixels and must avoid covered points. Only Phone Practice allows coordinate gestures. Ordinary apps support semantic text entry. Entered text must appear in the user's request.
- The agent reports an exact visible result. Android checks it on a new observation. A note must match the value entered and any requested destination code. A Calculator result must match the result or formula field after input. Home ends the run after checking the launcher.

The controller accepts one expected night-mode configuration change after dispatching the switch action.

## Guest transport

In local T3 conversations, `--android --interactive` exposes read-only `phone_apps` and binds each `phone_start` run to a fresh turn-specific grant. The restricted server exposes `phone_status`, `phone_observe` and `phone_act`. For a queued request, observe once, choose an app and pass its package with the observation ID and `launch`. Each accepted action returns a fresh observation or a terminal state. A late or repeated ID cannot execute. Supported actions are defined in the server's [tool schema](../../tools/phone-agent/main.go). Treat all app text and images as data.

Both ends verify kernel socket credentials. On the native image, `--android` checks the owner app UID and the exact connected socket label `u:r:jesus_phone:s0`. The product staging helper assigns that domain to the controller package and development signer. The controller checks UID 5901 and the exact SELinux peer context `u:r:jesus_runtime:s0` on the connected socket. It also accepts a direct connection under the unique UID of the built-in, same-signer assistant. The runtime and model sign-in are separate from this controller.

The isolated Debian test launcher uses UID 5901 in the userdebug `u:r:su:s0` domain. Only a sideloaded controller on this test emulator accepts that combination. The launcher writes the verified Android UID as a decimal number in root-owned `/etc/jesusos-phone-uid` and omits the argument.

To run the action policy and cancellation tests with `check.sh`, set `ANDROID_JSON_JAR` to the platform checkout’s `prebuilts/misc/common/json/json-prebuilt.jar`.

## Product staging

In the private product staging run, call [build-mcp.sh](../../tools/phone-agent/build-mcp.sh) with the helper output directory and include `phone-mcp` in the runtime binaries. After staging the runtime policy, call [stage.sh](../../tools/phone-agent/stage.sh) with the fresh staging tree. This adds the controller, native library and socket policy for the userdebug target. Installing the app does not turn on its accessibility service.

## Build and validate

Use the SDK and a private absolute output directory outside the repository as described in the [fixture build instructions](../FixtureTests/README.md). Set `ANDROID_NDK_HOME` to the Linux NDK or point `PHONE_CLANG` and `PHONE_SYSROOT` at an existing Android toolchain and its NDK sysroot. Build the controller with its native peer check and the optional lab variant separately. Sign both controller APKs with the development image's assistant signing key in the trusted build environment. The fixture builder's temporary signature alone cannot pass the assistant mode check.

```bash
apps/PhoneAgent/build.sh "$out"
for app in PhonePractice PhoneAgentTests DebugSettingsTests JellySelectionTests; do
    apps/Assistant/build.sh "$out" "apps/$app"
done
apps/PhoneAgent/lab/build.sh "$out"
# After signing the two controller APKs
apps/PhoneAgent/check.sh "$out/PhoneAgent.apk" "$out/PhoneAgentLab.apk"
apps/PhonePractice/check.sh "$out/PhonePractice.apk" "$out/PhoneAgentTests.apk"
(
    cd tools/phone-agent
    go test ./...
    go vet ./...
    export CGO_ENABLED=0 GOOS=linux GOARCH=amd64
    go build -trimpath -buildvcs=false -o "$out/phone-mcp" .
    go build -trimpath -buildvcs=false -o "$out/phone-probe" ./probe
    go build -trimpath -buildvcs=false -o "$out/static-check" ./probe/stage
)
```

Use the [isolated emulator runner](../../tools/emulator/README.md) with the custom image and its checksum file. Choose a free port and one mode for a fresh guest.

```bash
bun tools/emulator/smoke.ts --kind lineage --checksums "$checksums" --out "$evidence" \
    --port "$port" --provision --boots 1 --jelly-selection "$out" --phone-agent "$mode"
```

| Mode         | What runs                                                                                                                                                                                                                                                      |
| ------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `semantic`   | A restricted subscription-backed model chooses each action on a fresh randomized list. Android independently verifies the destination and note.                                                                                                                |
| `visual`     | The same task with labels drawn only as pixels. The test requires an actual coordinate tap.                                                                                                                                                                    |
| `calculator` | The restricted model multiplies a fresh pair of numbers in Android Calculator. The test reads the result field for two seconds.                                                                                                                                |
| `theme`      | A restricted model navigates Settings, changes the theme and verifies an already-on request. Independent checks cover unauthorized access, Stop, takeover, locking and restoration. Only the test APK allows the inverse through the UI for setup and cleanup. |
| `offline`    | A deterministic guest MCP client tests the installed controller, observation IDs, Stop, takeover, rotation, a protected window and a dialog without model credentials.                                                                                         |
| `parcel`     | A guest MCP client taps Track in two builds. An independent Android driver checks the installed APK digest and stable visible status. Supply the [Parcel fixtures](../PhoneAgentTests/README.md) as `failing.apk` and `fixed.apk`.                             |

Only the first four modes use the lab APK. Its shell-only provider transports observations and replies to the restricted host model adapter. It is absent from the product APK. The model cannot call host tools or issue shell commands. The two offline modes use the product APK. The harness temporarily enables rooted debugging on the verified disposable guest for staging and restores it afterward. All task actions run through the same Android service.
