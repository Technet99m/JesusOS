# Add JesusAssistant to the emulator image

Build the unmodified [LineageOS phone](../../README.md#build-and-test-the-phone) first. This optional step uses the existing `vendor/extra/product.mk` hook in `vendor/lineage/config/common.mk`. It adds the [JesusAssistant](../../apps/JesusAssistant) module only to `lineage_sdk_phone_x86_64` with the `userdebug` variant. The app still needs to be selected as the assistant on the phone.

The phone inherits `generic_system.mk`, which reserves the root and system paths. The target's relaxed artifact checks still reject unapproved additions there. Keep `product_specific: true,` in the app's `Android.bp` so Soong installs the APK under `product/app/JesusAssistant/` without an allowlist exception.

## Stage and verify

Use Bash, Python 3, `flock`, and GNU coreutils with `mv --exchange`, `--no-copy` and `--update=none-fail`. The private receipts directory must be on the same filesystem as the platform checkout, outside both source trees, owned by the build user with mode `700`. Use a trusted checkout and keep that directory for future updates and reverts.

Run from the root of the synced `default.xml` tree while Repo, builds and editors are idle. The build wrapper holds a shared lock on `vendor/` across both build steps. Verification can share it. Apply and revert need an exclusive lock and also lock Soong's `out/.lock` if it exists. They exit immediately on contention. Use the wrapper throughout. Direct builds with a new or custom output directory can bypass these checks.

```bash
manifest=/path/to/JesusOS
receipts=/path/to/private/product-receipts
mkdir -m 700 "$receipts"  # first use only
stage="$manifest/tools/platform/stage-product.sh"
"$stage" apply "$receipts"
"$stage" verify "$receipts"
```

Only `Android.bp`, `AndroidManifest.xml`, `src/**/*.java` and `res/**/*.xml` enter `vendor/extra/JesusAssistant/`. Keep the module self-contained. The script checks its name, package and app type. It excludes fixture packages, test directories, binaries and signing files. Source links are rejected. The generated product file and module inputs are listed in the printed run directory's `files.sha256`. Keep this inventory with the build evidence because Repo's manifest excludes these local additions.

Run [build-phone.sh](build-phone.sh) again from a fresh Bash process. Check that the image boots and the package `org.jesusos.assistant` is present before installing any test apps. Verify that the system can invoke the selected assistant from both the launcher and another unlocked app. The staging checks alone do not verify a successful Android build or boot.

## Update or revert

Edit the manifest checkout's app sources, then repeat `apply` and `verify`. An unchanged apply leaves the platform directory intact. Updates exchange directories atomically and retain the previous tree at `tree/` in the new apply run. Verification compares the platform with the last receipt and a fresh copy of the current inputs. It writes only to the private receipts directory.

To restore an unmodified source tree, stop any build, then run the following command from the platform root.

```bash
"$stage" revert "$receipts"
```

Revert moves the verified directory to the new run's `retired/`. Rebuild to remove the app from generated images. No operation adopts an existing unrelated `vendor/extra`. A missing receipt, changed directory identity, symlink or local edit stops the operation. Preserve the affected files and inspect the discrepancy before continuing.
