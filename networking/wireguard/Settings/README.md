# WireGuard in Android Settings

Open **Settings → Network & internet → VPN**. The WireGuard section opens the manager for **Manage tunnels**, **Import from file** and **Scan QR code**. Android still owns the add button, saved VPNs, app VPN configuration and connection consent. The manager owns the file picker, camera or image picker, configuration preview and encrypted storage. Settings sends only an explicit component and action.

## Provision a disposable JesusOS emulator

Use the [UI patches](../../../ui/README.md) in the [phone build](../../../tools/platform/product.md). Start with a clean platform tree or revert the old UI patches with the checkout that installed them. Cold boot a disposable copy of the matching x86_64 phone with its own existing userdata and encryption key.

For a package-only test on a matching image, verify the Settings APK has the same platform signer, package, shared UID and version as the built-in Settings. Use `adb -s "$serial" install -r "$settings_apk"` on the copy. An installed update can mask later changes in the system image. Use another clean copy to test the full image. Never uninstall Settings or clear its data.

Use the trusted [Live](../Live/README.md) build **with both import actions**. The offline manager and earlier launcher-only builds are incompatible. Keep the same signing identity on updates. Obtain the APK SHA-256 independently from the trusted build output. From the checkout with Bash, GNU coreutils and Android SDK platform-tools and build-tools 35.0.0 installed under `ANDROID_HOME`, run the following.

```bash
adb -s "$serial" emu avd name
networking/wireguard/Settings/provision.sh "$serial" "$live_apk" "$expected_apk_sha256"
```

Confirm the selected serial belongs to the intended disposable guest before provisioning. The helper verifies a private copy of the supplied APK, reads its signing certificate, checks the current emulator user, installs with replacement and records that public certificate SHA-256 in the user's secure setting `jesusos_wireguard_signer_sha256`. A different existing pin or signing identity stops the update. The helper never derives trust from the installed package. Keep the local signing key private.

Reopen the VPN screen after provisioning. To disable the shortcuts for that profile, delete only the pin with `adb -s "$serial" shell settings --user "$user" delete secure jesusos_wireguard_signer_sha256` and reopen the screen. This does not stop active tunnels or delete profiles.

## Manager contract

The current user must have `org.jesusos.wgmanager` with a single matching signer, an enabled `.TunnelService` protected by `android.permission.BIND_VPN_SERVICE`, and an exported, enabled `.LiveActivity` with the following filters.

| Control          | Action                                     | Filter category                    |
| ---------------- | ------------------------------------------ | ---------------------------------- |
| Manage tunnels   | `android.intent.action.MAIN`               | `android.intent.category.LAUNCHER` |
| Import from file | `org.jesusos.wgmanager.action.IMPORT_FILE` | `android.intent.category.DEFAULT`  |
| Scan QR code     | `org.jesusos.wgmanager.action.IMPORT_QR`   | `android.intent.category.DEFAULT`  |

Settings verifies availability on resume and again on each click. It adds no task flags, extras, URI grants or tunnel data. Missing trust, a disabled component or unsupported actions leave the controls disabled. Android's VPN restriction still applies.

## Checks

Run `ui/tests/run.sh "$platform"` and `bun test networking/wireguard/Settings`. The provisioning tests use a fake SDK and device.

On a disposable guest verify the disabled state first, then provision the manager. Wait through several VPN list refreshes. Try each shortcut, cancel each import and return to Settings. Verify the stock add dialog still opens and saved entries retain their controls. Check a restricted profile and an upgrade preserving an existing test tunnel. Use synthetic configurations only.
