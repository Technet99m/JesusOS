# JesusOS Assistant

This Android app opens a compact local thread panel through the launcher or Android’s assistant role. It requests no permissions. It never reads an incoming prompt, screen content or tool approval from an intent.

- **This phone** keeps up to 32 independent local threads in the current Android user's private app data. Each holds a draft and up to 64 clock results. Backup is disabled. Deleting a thread removes it from the saved state.
- **Save offline** keeps the draft when there is no model. Retry rechecks the local request. Text other than the exact command `/time` remains offline.
- **Review** asks to read and save the device time for the selected thread. **Run once** requires a fresh approval within 30 seconds. Stop, editing the request, switching threads, leaving the activity or restoring interrupted work cancels the approval.

This implements the [local fallback](../../PLAN.md#this-phone). It includes no model, remote transport, linked accounts, speech recognition or general tool execution. The [test assistant](../Assistant/README.md) is a separate package with simulated providers.

## Verify

Follow the [product staging instructions](../../tools/platform/product.md) after a successful baseline build. Select JesusOS Assistant as the default digital assistant to enable system invocation. The [emulator test](../PanelTests/README.md) checks the installed partition, temporarily assigns the role on an unconfigured device and tests persistence across a real reboot. The stock SDK control installs the panel into the disposable user profile instead.

Run the state tests on the host from this directory, with a private output location outside Git.

```sh
classes=$(mktemp -d)
javac --release 11 -encoding UTF-8 -Xlint:all -Werror -d "$classes" \
    src/org/jesusos/assistant/LocalThreads.java tests/LocalThreadsTest.java
java -cp "$classes" org.jesusos.assistant.LocalThreadsTest
```
