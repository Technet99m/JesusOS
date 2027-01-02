# Add JesusAssistant to the emulator image

Build the unmodified [upstream phone](../../README.md#build-and-test-the-phone) first. This optional step uses the existing `vendor/extra/product.mk` hook in `vendor/lineage/config/common.mk`. By default it adds [JesusAssistant](../../apps/JesusAssistant) to `lineage_sdk_phone_x86_64-userdebug`. The product overlay selects the preinstalled assistant by default. On an unlocked phone, hold Power to open the [assistant prompt](../emulator/README.md#check-the-reply-prompt). It starts in text-only mode until you enable screen access. Power and Volume Up open the power menu.

The phone inherits `generic_system.mk`, which reserves the root and system paths. The target's relaxed artifact checks still reject unapproved additions there. Keep `product_specific: true,` in the app's `Android.bp` so Soong installs the APK under `product/app/JesusAssistant/` without an allowlist exception.

## Add the camera and lock screen controls

Apply the [pinned patches](../../ui/ask/README.md) once in the synced platform projects before building. Check the revisions listed there and start with clean projects. This rebuilds the input dispatcher, system server, SystemUI, Aperture, Contacts and Settings from source. Keep the patch digests with the resolved manifest, since Repo does not record uncommitted platform changes. To remove the controls, reverse the same patches separately from reverting the staged product.

## Add the system theme

Both phone targets get the [JesusOS branding](../../ui/README.md#product-branding) through this step. After applying the Ask changes, run these from the manifest checkout. Set `PLATFORM` to the absolute path of the synced phone tree.

```sh
ui/tests/run.sh "$PLATFORM"
ui/apply.sh check "$PLATFORM"
ui/apply.sh apply "$PLATFORM"
ui/apply.sh check "$PLATFORM"
```

Apply once. The final check should show every listed project as applied. The theme uses a separate `vendor/jesus` product overlay that takes precedence over the unthemed workspace for new devices. Upgrades keep the existing workspace. See [Quick Settings](../../ui/quick-settings.md) for pull-down preferences and slider checks. Keep the platform patches and theme resources at the same revision as the [manifest checkout](../../ui/README.md). Use `ui/apply.sh revert "$PLATFORM"` with the same checkout to remove the theme before updating it.

## Stage and verify

Use Bash, Python 3, `flock`, and GNU coreutils with `mv --exchange`, `--no-copy` and `--update=none-fail`. The private receipts directory must be on the same filesystem as the platform checkout, outside both source trees, owned by the build user with mode `700`. Use a trusted checkout and keep that directory for future updates and reverts.

Run from the root of the synced `default.xml` tree while Repo, builds and editors are idle. The build wrapper holds a shared lock on `vendor/` across both build steps. Verification can share it. Apply and revert need an exclusive lock and also lock Soong's `out/.lock` if it exists. They exit immediately on contention. Use the wrapper throughout. Direct builds with a new or custom output directory can bypass these checks.

```bash
manifest=/path/to/JesusOS
# Prepare this private directory once using tools/local-agent/README.md.
export JESUSOS_LOCAL=/path/to/pinned-local-runtime
export PATH="$PWD/prebuilts/go/linux-x86/bin:$PATH"
receipts=/path/to/private/product-receipts
mkdir -m 700 "$receipts"  # first use only
stage="$manifest/tools/platform/stage-product.sh"
"$stage" apply "$receipts"
"$stage" verify "$receipts"
```

Keep `JESUSOS_LOCAL` set for both apply and verify. With this directory the script stages the pinned runtime and web client, compiled service and bridge, init and product policy, the first Home layout and the [Phone Use controller](../../apps/PhoneAgent/README.md). The controller’s accessibility service remains off until enabled in Android Settings. See [local prerequisites](../local-agent/README.md). The Home layout applies when Launcher3 creates the default 4×5 or 5×5 grid. Existing profiles keep their layouts. The public emulator test key is unsuitable for a physical device. Without this variable the script stages an app-only development build, which cannot connect to a local environment.

Only `Android.bp`, `AndroidManifest.xml`, `src/**/*.java` and `res/**/*.xml` of `apps/JesusAssistant`, and the `src` and `res` files of `apps/QuickChat`, enter `vendor/extra/JesusAssistant/`. Both become one app, and two files with the same path are rejected. Keep the module self-contained. The script checks its name, package and app type. The app module excludes fixture packages, test directories, binaries and signing files. Source links are rejected. The generated product file and module inputs are listed in the printed run directory's `files.sha256`. Keep this inventory with the build evidence because Repo's manifest excludes these local additions.

Run [build-phone.sh](build-phone.sh) again from a fresh Bash process. Check that the image boots and the package `org.jesusos.assistant` is present before installing any test apps. Verify that the system can invoke the selected assistant from both the launcher and another unlocked app. The staging checks alone do not verify a successful Android build or boot.

## Background phone settings

A local T3 chat can read and change [ordinary phone settings](../../apps/PhoneAgent/README.md#system-controls-without-phone-use) such as volume, brightness, Wi-Fi and Bluetooth, with any app in front and Phone Use off. The runtime connects to the abstract socket `org.jesusos.system.v1` in the `org.jesusos.phoneagent` process.

The product grants the controller only what this needs. Staging refuses anything wider.

- [permissions.txt](../../apps/PhoneAgent/permissions.txt) is the whole list of its permissions. None needs a privileged app or an allowlist. Android grants `WRITE_SETTINGS` and the two Wi-Fi permissions to a preinstalled app. `BLUETOOTH_CONNECT` is a runtime permission, and Do Not Disturb access has its own page in Android Settings. Only the user can allow these two, so do not add a default grant for them.
- `android:persistent="true"` starts the process at first unlock. Android 17 silently ignores volume changes from an ordinary background process. It also means `adb install -r` cannot update the built-in controller. The lab suites that install their own copy need an image staged without `JESUSOS_LOCAL`.
- No new SELinux allow rule. A `neverallow` in [jesus_phone.te](../phone-agent/jesus_phone.te) stops the policy build if another app or service may connect.

The cross-layer test runs the real `phone-mcp` against the real endpoint classes in a private user and network namespace. Android's settings, audio and radio services, the SELinux labels and the persistent process are simulated. It needs Go, a JDK 17 or later and the same JSON library as the [controller checks](../../apps/PhoneAgent/check.sh). Without that variable it is skipped.

```bash
ANDROID_JSON_JAR=/path/to/json.jar bun test tools/platform/system-controls.test.ts
```

[device-actions.test.ts](device-actions.test.ts) does the same for [device actions](../../apps/PhoneAgent/README.md#device-actions), from `phone-mcp` to the question on the card. It needs `ANDROID_ALL_JAR`, an android-all library for Android 17, instead of the JSON library.

Check the rest on a booted image that has never had Phone Use enabled. Unlock it once, sign the local T3 chat in, then open another app.

```bash
adb shell dumpsys package org.jesusos.phoneagent | grep WRITE_SETTINGS     # granted=true
adb shell ps -AZ | grep org.jesusos.phoneagent                             # u:r:jesus_phone:s0
adb shell settings get secure enabled_accessibility_services               # no phoneagent
adb shell dumpsys window | grep mCurrentFocus                              # the other app
adb shell cmd media_session volume --stream 3 --get
adb shell settings get system screen_brightness
adb shell settings get system screen_brightness_mode
```

Then check in the chat what the host tests can only simulate:

- Wi-Fi off and on with the radio’s real delay, and in airplane mode, where Android must refuse.
- Bluetooth before and after **Nearby devices** is allowed. `consent.open` must show Android’s dialog over another app, and a second denial must leave the switch refused.
- Silent mode before and after Do Not Disturb access is allowed.
- Auto-rotate off in landscape, which must keep landscape, and then each `screen_rotation`.
- Ring, notification, alarm and call volume from the background.

Ask the chat to change each setting while the other app stays in front, for example from a linked T3 client. Repeat the last four commands. The values must match the chat's reply, and the mode and front app must not change. Repeat with adaptive brightness on and after a reboot.

## Include the native mobile client

For a local runtime image, you can also stage a [source-built release](../native-agents/README.md) of `org.jesusos.mobile`. Set these variables before both `apply` and `verify`, alongside `JESUSOS_LOCAL`. Use the lowercase SHA-256 from the verified release record. Keep the APK outside the source trees and provide an absolute path without symlinks or hard links.

```bash
export JESUSOS_MOBILE_APK=/path/to/release/JesusMobile.apk
export JESUSOS_MOBILE_SHA256='replace-with-verified-release-digest'
export ANDROID_HOME=/path/to/android-sdk
```

Staging uses `$ANDROID_HOME/build-tools/35.0.0/aapt2`. You can set `JESUSOS_AAPT2` to the executable path instead. The script checks the copied APK against the pin, inspects the release manifest and checks the bundled JavaScript and `libappmodules.so` for the selected target (`x86_64` or `arm64-v8a`). Use a separate digest for each release artifact. Unset both mobile variables and repeat `apply` and `verify` to omit the client.

Only the selected userdebug product includes `JesusMobile`. Soong signs the imported APK with the assistant's key, using `testkey` on the emulator and `:jesusos_client` on the handset. After building, compare the signer digests of `product/app/JesusMobile/JesusMobile.apk` and `product/app/JesusAssistant/JesusAssistant.apk` with `apksigner verify --print-certs`. Soong may strip unused native libraries and replaces the signature, so the input digest applies only to the staged APK.

## Stage for OnePlus 8 Pro

Use a separate platform checkout synced with `instantnoodlep.xml` and a new private receipts directory. Prepare the required [arm64 runtime](../local-agent/ARTIFACTS.md#arm64) in its own directory.

Handset images require a dedicated app signing identity. Keep it outside version control and preserve it for upgrades. In the platform tree, use a private `vendor/lineage-priv/keys/jesusos/` directory (mode 700) containing these regular files.

- `Android.bp`, an exact copy of [handset-certificate.bp.example](handset-certificate.bp.example)
- `jesusos_client.x509.pem`, the public X.509 certificate
- `jesusos_client.pk8`, its matching Android signing key, readable only by the build user

Staging checks the public key against the AOSP signing certificates under `build/make/target/product/security`. It binds JesusAssistant, JesusPhoneAgent, optional JesusMobile and the two SELinux package labels to the same identity. It checks the private file's permissions without reading or copying its contents. Soong needs the key to sign the apps. After building, compare each installed APK signer digest from `apksigner verify --print-certs` with the intended certificate and verify the signer and both package labels in `product/etc/selinux/product_mac_permissions.xml`. App signing alone does not secure the rest of the image.

From the handset platform root, repeat the staging commands above with these exports in place of the emulator runtime setting.

```bash
export JESUSOS_ARCH=arm64
export JESUSOS_LOCAL=/path/to/private/arm64
```

Download the [official Android release](https://github.com/ardia-browser/ardia/releases/tag/android-v1.1.5) once before staging. Keep the APK outside Git. Staging checks the copied bytes against [the release digest](ardia.sha256). Ardia keeps its upstream signature and runs as an ordinary product app. Android uses it as the default browser for new profiles. Jelly remains available. Upgrades preserve existing browser choices and dock icons.

```bash
gh release download android-v1.1.5 --repo ardia-browser/ardia --pattern Ardia-1.1.5.apk --dir "$JESUSOS_LOCAL"
(cd "$JESUSOS_LOCAL" && sha256sum --check "$manifest/tools/platform/ardia.sha256")
```

Also download [F-Droid 2.0.3](https://f-droid.org/en/packages/org.fdroid.fdroid/) for the OnePlus. It keeps the upstream signature and uses Android’s normal app installation flow. The product includes no privileged extension. When updating the pin, [verify F-Droid’s release signature](https://f-droid.org/docs/Verifying_Downloaded_APK/) first.

```bash
apk=org.fdroid.fdroid_2000053.apk
curl --fail --location --proto '=https' "https://f-droid.org/repo/$apk" -o "$JESUSOS_LOCAL/$apk"
(cd "$JESUSOS_LOCAL" && sha256sum --check "$manifest/tools/platform/fdroid.sha256")
```

Keep both variables and any [private trust inputs](trust.md) unchanged between `apply` and `verify`. This selects `lineage_instantnoodlep-userdebug` for the app, Power shortcut, runtime and Phone Use controller. It omits the emulator camera overlay. The emulator wrapper and boot tests are specific to the emulator. Apply the same theme and system controls to the matching handset platform projects. A successful stage leaves the device build, signing, SELinux checks and hardware validation outstanding.

Run `verify` immediately before every handset build. Keep the signing files unchanged through the build and ensure `PRODUCT_CERTIFICATE_OVERRIDES` does not replace any app's signer. Run `apply` again after any certificate change. The policy build tracks the certificate digest in the staged `keys.conf` and can otherwise reuse a stale signer on an incremental build. Always check the resulting APKs and policy together.

### Include Telex on the OnePlus

The [Telex build wrapper](../../apps/Relay/build.sh) reads the pinned Android source tree from a local [Telex monorepo](https://github.com/Technet99m/Telex) checkout. It works with a sibling directory named `telex` (or the old `relay` directory) or the path in `RELAY_SOURCE`. Fetch the revision containing the [Android build inputs](https://github.com/Technet99m/Telex/tree/3b8be5d6a95652670ab6e10080c351144a2c8693/android) before building. The wrapper extracts only the approved Git tree, so desktop updates and local edits do not affect handset builds. Builds that omit Telex need no access to that repository.

Use a private Linux x86-64 build directory outside Git, JDK 21, Android SDK 36, Build Tools 36.0.0, CMake 3.22.1 and NDKs 27.2.12479018 and 28.2.13676358. Staging defaults to Build Tools 35.0.0. If only 36.0.0 is installed, set `JESUSOS_AAPT2` to `$ANDROID_HOME/build-tools/36.0.0/aapt2`. Each build directory must be new. Keep the checkout, Gradle cache and APK private. The app ID and hash are embedded in the APK.

Telex retains the Relay package name and signing identity for in-place updates. Register a separate [Telegram application](https://core.telegram.org/api/obtaining_api_id) for `org.jesusos.relay`. Put its numeric ID and 32-character hash in separate owner-only files. Use the same APK and independently checked SHA-256 for both product staging steps.

```bash
export RELAY_SOURCE=/absolute/path/to/telex
export RELAY_API_ID_FILE=/absolute/private/relay/id
export RELAY_API_HASH_FILE=/absolute/private/relay/hash
"$manifest/apps/Relay/build.sh" handset /absolute/private/relay/build
export JESUSOS_RELAY_APK=/absolute/private/relay/build/TMessagesProj_AppStandalone/build/outputs/apk/afat/standalone/app.apk
export JESUSOS_RELAY_SHA256='replace-with-verified-lowercase-sha256'
```

Give Soong a dedicated `vendor/lineage-priv/keys/relay/` directory with mode 700 and the [certificate template](handset-certificate.bp.example) as `Android.bp`, replacing `jesusos_client` with `jesusos_relay`. Keep `jesusos_relay.x509.pem` and owner-only `jesusos_relay.pk8` there. Preserve this identity across updates. After assembly, verify the signer with `apksigner verify --print-certs` and run `zipalign -c -P 16 4` on `product/app/JesusRelay/JesusRelay.apk`. Telex runs as an ordinary app with Android permission prompts. Leave both staging variables unset to omit it.

For isolated UI testing, use `build.sh emulator /absolute/private/relay/test`. This builds a credential-free x86-64 debug APK in `TMessagesProj_AppStandalone/build/outputs/apk/afat/debug/app.apk`. Live sign-in requires the configured client. This fork uses the standalone notification path without Google services. Upstream reserves passkeys and Firebase phone-number verification for its own app. Retain the Telegram API disclosure, sponsored messages and [API terms](https://core.telegram.org/api/terms). Provide the pinned source, patch and build scripts under the [upstream license](https://github.com/TelegramMessenger/Telegram-Android/blob/6121048fa20114a8a44534ffad0758a5587be63d/LICENSE) when distributing builds.

### Include the ARM64 WireGuard test app

Build the [WireGuard Live](../../networking/wireguard/Live/README.md) APK with only the stored `lib/arm64-v8a/libwg.so`. Verify its checksum independently. Set both values for `apply` and `verify`, or leave both unset to omit the app.

```bash
export JESUSOS_WG_APK=/absolute/private/path/to/Live.apk
export JESUSOS_WG_SHA256='replace-with-verified-lowercase-sha256'
```

Provide a separate owner-only `vendor/lineage-priv/keys/wireguard/` directory (mode 700). Use the [certificate template](handset-certificate.bp.example) as `Android.bp` with both occurrences of `jesusos_client` replaced by `jesusos_wg`. Supply `jesusos_wg.x509.pem` and owner-only `jesusos_wg.pk8`. Keep the private signing material outside Git. Never reuse the assistant, platform or public development keys. Soong re-signs this ordinary product app. It must have no assistant signature permissions, shared UID or privileged grants. The APK retains `testOnly=true` and still needs VPN consent.

After assembly verify the signer with `apksigner verify --print-certs` and check `zipalign -c -P 16 4` on `product/app/JesusWireGuard/JesusWireGuard.apk`. Confirm the library is still stored uncompressed and byte-identical to the input. See the [handset readiness checklist](instantnoodlep.md) before considering a hardware test.

### Check the handset components

Use the upstream product setup to load the Qualcomm namespaces. In the staged handset checkout, compile just the app, controller, overlay, runtime and policy targets. Keep the checkout idle throughout this check.

```bash
source build/envsetup.sh
breakfast instantnoodlep userdebug
test "$TARGET_PRODUCT" = lineage_instantnoodlep && test "$TARGET_BUILD_VARIANT" = userdebug || exit 1
"$stage" verify "$receipts" || exit 1
m -j4 Ardia FDroid JesusAssistant JesusPhoneAgent ${JESUSOS_MOBILE_APK:+JesusMobile} ${JESUSOS_WG_APK:+JesusWireGuard} ${JESUSOS_RELAY_APK:+JesusRelay} JesusShortcutOverlay JesusRuntime selinux_policy precompiled_sepolicy
```

The peer is a product-only JNI library. Soong must select its product variant even on devices with product interface enforcement off. Use a private scratch directory outside the platform checkout for the APK check. Set `test_dir` to its absolute path and make the SDK and JDK available.

```bash
cp "$ANDROID_PRODUCT_OUT/product/app/JesusPhoneAgent/JesusPhoneAgent.apk" "${test_dir:?}/"
JESUSOS_ARCH=arm64 "$manifest/apps/PhoneAgent/check.sh" "$test_dir/JesusPhoneAgent.apk"
```

The check expects `lib/arm64-v8a/libjesus_phone_peer.so`. It defaults to `x86_64` for the emulator. A successful component build still leaves image assembly, boot, live SELinux labels and hardware behavior untested.

## Update or revert

Edit the manifest checkout's app sources, then repeat `apply` and `verify`. An unchanged apply leaves the platform directory intact. Updates exchange directories atomically and retain the previous tree at `tree/` in the new apply run. Verification compares the platform with the last receipt and a fresh copy of the current inputs. It writes only to the private receipts directory.

To restore an unmodified source tree, stop any build, then run the following command from the platform root.

```bash
"$stage" revert "$receipts"
```

Revert moves the verified directory to the new run's `retired/`. Rebuild to remove the app from generated images. No operation adopts an existing unrelated `vendor/extra`. A missing receipt, changed directory identity, symlink or local edit stops the operation. Preserve the affected files and inspect the discrepancy before continuing.
