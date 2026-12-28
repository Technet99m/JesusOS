# Tunnel lab

Tunnel lab is a test-only Android app for managing synthetic WireGuard profiles on one Android user. It runs the [importer and controller](../profiles/README.md) and saves approved configurations through the [encrypted profile store](../store/README.md). All tunnel actions use an in-memory simulation. The app requests no permissions, has no VPN service and changes no networking settings.

## Build and check

Use JDK 21, Android SDK platform 35, build-tools 35.0.0 and the [SDK fixture builder](../../../apps/Assistant/README.md#build-and-verify) prerequisites. Set `ANDROID_HOME` and run from the repository root.

```sh
out=$(mktemp -d ../tunnel-lab.XXXXXXXX)
networking/wireguard/Manager/check.sh "$out"
apps/Assistant/build.sh "$out" networking/wireguard/ManagerTests
```

The first command after directory creation runs the host tests, compiles against the Android SDK, builds `Manager.apk` and checks the packaged manifest. Host tests exercise approvals, validation, route conflicts, independent simulations, save and deletion failures, unavailable profiles and the 32-profile limit. They use an in-memory store.

The last command builds [ManagerTests.apk](../ManagerTests/README.md) with the same local signing key. Keep the output directory private. It contains both APKs, the key, its password and intermediate files.

## Try the app

Use an unlocked disposable emulator on Android 13 or later. Install `Manager.apk` as a test package and open **Tunnel lab**. Use only generated, disposable configurations. Never enter a real private key.

1. Paste one synthetic configuration into the masked field and choose **Validate**. Each peer endpoint must be in `192.0.2.0/24`, `198.51.100.0/24`, `203.0.113.0/24`, `2001:db8::/32` or the emulator host alias `10.0.2.2`. These restrictions cannot determine whether a key itself is synthetic.
2. Check the assigned profile number and the peer and route counts. Choose **Save encrypted** to store the complete configuration, including keys and comments, or **Discard** to forget it. Validation never writes the configuration to disk. A rejected profile shows a reason and, when available, a line number.
3. Import a second profile with a different interface identity and different routes. Choose **Start** on both. **Restart** on the first profile increments only its run number. **Stop** leaves the other simulation running.
4. Leave the app and reopen it. Saved profiles reload stopped. Unsaved input, pending reviews and run numbers disappear. To remove a stopped profile, choose **Delete** and confirm removal of its storage key.

The app accepts user-initiated paste through Android's editor. It never queries the clipboard or reads configuration data from an intent. Autofill, content capture, editor state saving and screenshots are disabled. Input and keys can remain in process memory until garbage collection. The system clipboard and keyboard remain outside the app's control.

Use the [guest tests](../ManagerTests/README.md) for an automated run without manually handling any keys. The simulation cannot demonstrate a handshake, packet forwarding, leak protection or DNS behavior.
