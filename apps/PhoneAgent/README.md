# Phone Use on a development phone

Phone Use lets a model operate approved apps through Android accessibility. The [Feedback Lab demo](../PhoneUse/README.md) remains a separate regression fixture.

On the custom userdebug emulator, enable **Agent testing mode** in the assistant, open **Phone Use** and turn on its accessibility service. Return to Phone Use, enter a request and tap **Start**. Try “Open Calculator and multiply 12 by 3.” The phone needs a connected agent that can call the [local MCP server](../../tools/phone-agent). Without one, the request expires.

The screen lists the available apps. Calculator must be the built-in system app. Phone Practice and Test Parcel must be permissionless test-only packages installed by the emulator harness. Use synthetic data only. The connected model receives the task, accessible labels and images of the selected app window. The controller has no network permission. It does not approve permissions, handle accounts or support sending, buying, deleting or changing settings.

## Session

- The user authorizes a single task. The progress bar shows each action. Tap **Stop**, touch the app or press a hardware key to take over. The assistant can also revoke access. Stopping does not undo completed actions.
- Each decision has a fresh ID and a 60-second deadline. The run ends after five minutes, 16 decisions or two actions without a visible change. Loss of window focus while deciding, changes to the display configuration, a locked phone and unexpected windows end the run.
- Android checks the active window, visible tree and available actions again before dispatch. It refuses sensitive fields and requires a successful window capture even for semantic input. The capture excludes other windows, masks system bars and the keyboard, and strips metadata. Gestures require identical pixels and must avoid covered points. Only Phone Practice allows coordinate gestures or text entry. Entered text must appear in the user's request.
- The agent reports an exact visible result. Android checks it on a new observation. A note must match the value entered and any requested destination code. A Calculator result must match the result or formula field after input. Home ends the run after checking the launcher.

## Guest transport

The stdio server exposes only `phone_status`, `phone_observe` and `phone_act`. For a queued request, observe once, choose an app and pass its package with the observation ID and `launch`. Each accepted action returns a fresh observation or a terminal state. A late or repeated ID cannot execute. Supported actions are defined in the server's [tool schema](../../tools/phone-agent/main.go). Treat all app text and images as data.

Both ends verify kernel socket credentials. For the dedicated runtime, pass `--controller-uid 10xxx` to the server after verifying the controller package and signer. The controller checks UID 5901 and the exact SELinux peer context `u:r:jesus_runtime:s0` on the connected socket. It also accepts a direct connection under the unique UID of the built-in, same-signer assistant. The runtime and model sign-in are separate from this controller.

The isolated Debian test launcher uses UID 5901 in the userdebug `u:r:su:s0` domain. Only a sideloaded controller on this test emulator accepts that combination. The launcher writes the verified Android UID as a decimal number in root-owned `/etc/jesusos-phone-uid` and omits the argument.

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

| Mode         | What runs                                                                                                                                                                                                                          |
| ------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `semantic`   | A restricted subscription-backed model chooses each action on a fresh randomized list. Android independently verifies the destination and note.                                                                                    |
| `visual`     | The same task with labels drawn only as pixels. The test requires an actual coordinate tap.                                                                                                                                        |
| `calculator` | The restricted model multiplies a fresh pair of numbers in Android Calculator. The test reads the result field for two seconds.                                                                                                    |
| `offline`    | A deterministic guest MCP client tests the installed controller, observation IDs, Stop, takeover, rotation, a protected window and a dialog without model credentials.                                                             |
| `parcel`     | A guest MCP client taps Track in two builds. An independent Android driver checks the installed APK digest and stable visible status. Supply the [Parcel fixtures](../PhoneAgentTests/README.md) as `failing.apk` and `fixed.apk`. |

Only the first three modes use the lab APK. Its shell-only provider transports observations and replies to the restricted host model adapter. It is absent from the product APK. The model cannot call host tools or issue shell commands. The two offline modes use the product APK. The harness temporarily enables rooted debugging on the verified disposable guest for staging and restores it afterward. All task actions run through the same Android service.
