# Add JesusAssistant to the emulator image

Build the unmodified [LineageOS phone](../../README.md#build-and-test-the-phone) first. This optional step uses the existing `vendor/extra/product.mk` hook in `vendor/lineage/config/common.mk`. By default it adds [JesusAssistant](../../apps/JesusAssistant) to `lineage_sdk_phone_x86_64-userdebug`. The product overlay selects the preinstalled assistant by default. Long-press Power opens T3 Code before any screen-access opt-in. Power and Volume Up open the power menu.

The phone inherits `generic_system.mk`, which reserves the root and system paths. The target's relaxed artifact checks still reject unapproved additions there. Keep `product_specific: true,` in the app's `Android.bp` so Soong installs the APK under `product/app/JesusAssistant/` without an allowlist exception.

## Add the camera and lock screen controls

Apply the [pinned patches](../../ui/ask/README.md) once in the synced platform projects before building. Check the revisions listed there and start with clean projects. This rebuilds the input dispatcher, system server, SystemUI, Aperture, Contacts and Settings from source. Keep the patch digests with the resolved manifest, since Repo does not record uncommitted platform changes. To remove the controls, reverse the same patches separately from reverting the staged product.

## Add the system theme

After applying the Ask changes, run these from the manifest checkout. Set `PLATFORM` to the absolute path of the synced phone tree.

```sh
ui/tests/run.sh "$PLATFORM"
ui/apply.sh check "$PLATFORM"
ui/apply.sh apply "$PLATFORM"
ui/apply.sh check "$PLATFORM"
```

Apply once. The final check should show all six projects as applied. The theme uses a separate `vendor/jesus` product overlay that takes precedence over the unthemed workspace for new devices. Upgrades keep the existing workspace. Keep the platform patches and theme resources at the same revision as the [manifest checkout](../../ui/README.md). Use `ui/apply.sh revert "$PLATFORM"` with the same checkout to remove the theme before updating it.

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

Only `Android.bp`, `AndroidManifest.xml`, `src/**/*.java` `res/**/*.xml` and the rich answer script `res/raw/live_page.js` enter `vendor/extra/JesusAssistant/`. Keep the module self-contained. The script checks its name, package and app type. The app module excludes fixture packages, test directories, binaries and signing files. Source links are rejected. The generated product file and module inputs are listed in the printed run directory's `files.sha256`. Keep this inventory with the build evidence because Repo's manifest excludes these local additions.

Run [build-phone.sh](build-phone.sh) again from a fresh Bash process. Check that the image boots and the package `org.jesusos.assistant` is present before installing any test apps. Verify that the system can invoke the selected assistant from both the launcher and another unlocked app. The staging checks alone do not verify a successful Android build or boot.

## Stage for OnePlus 8 Pro

Use a separate platform checkout synced with `instantnoodlep.xml` and a new private receipts directory. Prepare the required [arm64 runtime](../local-agent/ARTIFACTS.md#arm64) in its own directory.

Handset images require a dedicated app signing identity. Keep it outside version control and preserve it for upgrades. In the platform tree, use a private `vendor/lineage-priv/keys/jesusos/` directory (mode 700) containing these regular files.

- `Android.bp`, an exact copy of [handset-certificate.bp.example](handset-certificate.bp.example)
- `jesusos_client.x509.pem`, the public X.509 certificate
- `jesusos_client.pk8`, its matching Android signing key, readable only by the build user

Staging checks the public key against the AOSP signing certificates under `build/make/target/product/security`. It binds both app modules and the two SELinux package labels to the same identity. It checks the private file's permissions without reading or copying its contents. Soong needs the key to sign the apps. After building, compare both installed APK signer digests from `apksigner verify --print-certs` with the intended certificate and verify the signer and both package labels in `product/etc/selinux/product_mac_permissions.xml`. App signing alone does not secure the rest of the image.

From the handset platform root, repeat the staging commands above with these exports in place of the emulator runtime setting.

```bash
export JESUSOS_ARCH=arm64
export JESUSOS_LOCAL=/path/to/private/arm64
```

Keep both variables and any [private trust inputs](trust.md) unchanged between `apply` and `verify`. This selects `lineage_instantnoodlep-userdebug` for the app, Power shortcut, runtime and Phone Use controller. It omits the emulator camera overlay. The emulator build wrapper, platform patches and boot tests above are specific to the emulator. A successful stage leaves the device build, signing, SELinux checks and hardware validation outstanding.

Run `verify` immediately before every handset build. Keep the signing files unchanged through the build and ensure `PRODUCT_CERTIFICATE_OVERRIDES` does not replace either app's signer. Run `apply` again after any certificate change. The policy build tracks the certificate digest in the staged `keys.conf` and can otherwise reuse a stale signer on an incremental build. Always check the resulting APKs and policy together.

### Check the handset components

Use Lineage's product setup to load the Qualcomm namespaces. In the staged handset checkout, compile just the app, controller, overlay, runtime and policy targets. Keep the checkout idle throughout this check.

```bash
source build/envsetup.sh
breakfast instantnoodlep userdebug
test "$TARGET_PRODUCT" = lineage_instantnoodlep && test "$TARGET_BUILD_VARIANT" = userdebug || exit 1
"$stage" verify "$receipts" || exit 1
m -j4 JesusAssistant JesusPhoneAgent JesusShortcutOverlay JesusRuntime selinux_policy precompiled_sepolicy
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
