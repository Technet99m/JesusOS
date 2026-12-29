# OnePlus 8 Pro hardware readiness

This checklist covers a private, unlocked userdebug test. Build success alone does not establish bootability, verified boot or recovery. Stop before unlocking or writing a partition until the owner approves a separate hardware session.

## Record the stock baseline

- Confirm the exact model, sales region and firmware channel from the handset and original records. The [LineageOS device definition](https://github.com/LineageOS/lineage_wiki/blob/main/_data/devices/instantnoodlep.yml) lists IN2020, IN2021, IN2023 and IN2025. Stop for a mismatch, conversion or uncertain region. Do not infer a region from the language or SIM.
- Check the [current installation guide](https://wiki.lineageos.org/devices/instantnoodlep/install/) for the required firmware. Record the exact stock Android 13 build, security patch, baseband, bootloader state and active A/B slot. Verify the latest applicable stock update for that region. Keep IMEI, serial numbers and accounts out of logs.
- On stock, record baseline results for boot and reboot, calls and SMS with consent, mobile data and VoLTE, both SIM slots where available, Wi-Fi, Bluetooth, GNSS, NFC, cameras, microphone, speaker, wired and wireless charging, USB data, touch, brightness, refresh rate, fingerprint unlock, alert slider, power and volume keys. Measure suspend drain over a recorded interval. Do not make test calls to emergency services.

The [device product definition](https://github.com/LineageOS/android_device_oneplus_instantnoodlep/blob/4187bfac8b4254754954971f735a88015a8d735d/lineage_instantnoodlep.mk) sets the model to `IN2025` and overrides the fingerprint with an Android 13 stock value. A custom ROM can therefore report that model and `release-keys` regardless of the physical unit or actual signer. Check the original stock records and cryptographic signatures separately.

## Preserve data and a route back

- Unlocking wipes user data. Back up media, local files, messages, app exports, authenticator recovery options and account recovery information. Verify a sample restore off-device, confirm account access independently and keep the backup encrypted. Record omissions before proceeding.
- Obtain a full OEM stock recovery package and documented restoration method for the exact model, region and firmware channel. Verify provenance, signature, integrity and downgrade constraints before use. Keep the matching host tools and required drivers offline. Confirm a working cable, battery charge, bootloader and recovery access, and a service fallback if the device cannot enter either mode.
- Check the target-files `META/ab_partitions.txt` and `RADIO/` inventory against the verified extraction. This device can include bootloader and modem firmware such as `abl`, `xbl` and `modem` in the OTA. Verify compatibility for the physical unit before any sideload.
- A LineageOS reference build, a custom recovery and an inactive slot are all insufficient as stock rollback plans. Never mix regions, import another phone's calibration data or assume that switching slots undoes shared firmware changes. Stop if any required stock file or recovery step is unverified.
- If a test fails, preserve redacted diagnostics and the slot state. Use only the verified matching restoration procedure with owner approval. Verify stock boot and repeat the baseline before restoring data. Leave the bootloader unlocked on custom or mixed images. Any future relock requires a separately verified, completely stock state and explicit approval.

## Qualify the image

1. Keep a resolved Repo manifest, device pins, vendor extraction hashes and warnings, applied patches, product receipts, tool versions, public signer fingerprints and build logs together. Keep private keys separately backed up under controlled access. Losing the keys can break OTA and application upgrades.
2. Follow [product staging](product.md#stage-for-oneplus-8-pro) and the [device build guide](https://wiki.lineageos.org/devices/instantnoodlep/build/). Configure durable private OS, recovery/OTA, app and AVB identities. Audit APEX, prebuilt and vendor signatures separately. Inspect the effective AVB flags. The upstream board configuration disables verification and hashtrees even when using private keys. This target is for development only.
3. After selecting the handset and verifying the product, run `m -j4 bacon`. Require the complete OTA, matching recovery, boot, dtbo, vbmeta and super_empty images from the same build. Verify the target-files archive, OTA signature and payload, image headers, partition sizes and hashes. Keep all binaries private. Verify the installed product apps and runtime ABI, signer separation, SELinux policy and absence of permissive overrides.
4. Before an approved hardware test, require [emulator acceptance](../../PLAN.md#oneplus-8-pro-sign-off), verified stock recovery and a complete backup. Follow the current device guide for the matching boot stack. During the test verify SELinux is enforcing, check live process labels and denials, repeat the stock baseline, reboot twice and repeat assistant, Phone Use, network loss and recovery scenarios. Record failures without personal data.
