# Private OnePlus 8 Pro updates

Use LineageOS 24.0 Updater on the `instantnoodlep` userdebug product. The phone downloads a signed ZIP, verifies it and uses Android's A/B installer. The operator decides when to publish a release. The user still chooses when to install and reboot.

## Bootstrap

Keep configuration, TLS keys, and build outputs outside Git. Use a static private IPv4 address reachable from the phone over the LAN or WireGuard. The server listens on that address on TCP 8443. Restrict access at the VPN or firewall to trusted peers. There is no additional HTTP login. Both channels are visible to anyone who can reach this listener.

1. Create a mode 700 directory with two mode 600 files, `host` (the private IPv4 address only) and `ca.pem` (a dedicated public TLS CA). Issue a server certificate with that IP in its subject alternative names. Keep the CA key separate from the service.
2. From the synced platform root with a clean `packages/apps/Updater` checkout, run `python3 -IB "$manifest/tools/ota/configure.py" "$config" experimental` before compiling. Use `stable` for a stable image. Only Updater trusts this CA for the chosen host. Like its notification permission, Updater’s Android 17 local network permission is granted by default and can be revoked in Settings. Repeating the same configuration is safe. Use clean Updater sources to change it. The first new build can trigger a notification even on a previously empty feed.
3. Build and verify the normal signed full package. Preserve the matching target-files ZIP separately before the next build. Verify the actual device, firmware, signing identity, installed build, backup and recovery path before installation. Use **System updates → Install local update** for the first verified full package. The previous image still checks the upstream feed.

## Publish

Run `bun tools/ota/feed.ts "$feed"` with the platform host tools `check_ota_package_signature` and `delta_generator`, OpenSSL and unzip in PATH. At startup the verifier reads each ZIP into memory and extracts its payload. Allow RAM for the largest ZIP and point `TMPDIR` to a private directory with room for the largest uncompressed payload. Use a separate mode 700 feed directory containing:

- `host`, `server.pem` (server certificate chain), `server.key` (TLS key) and `releasekey.x509.pem` (the public OTA signer trusted by the existing build). The server has no use for a private ROM signing key.
- Optional `experimental` and `stable` directories pointing to immutable verified releases. Each contains `full.zip` and optionally `delta.zip`. Absent channels return an empty list. Stop the service before switching releases, then restart it to reverify the files.

To produce a delta, use the matching platform host tools in the configured build environment:

```sh
ota_from_target_files --max_threads=4 -k "$signing/releasekey" -i "$old/target_files.zip" "$new/target_files.zip" "$new/delta.zip"
bash tools/ota/verify.sh "$signing/releasekey.x509.pem" "$new/full.zip" "$new/target_files.zip"
bash tools/ota/verify.sh "$signing/releasekey.x509.pem" "$new/delta.zip" "$new/target_files.zip" "$old/target_files.zip"
```

Set `TMPDIR` to a private directory with space for unpacked partition images. Verification uses Android’s host tools to replay each payload into temporary files and compare every A/B partition before publication. Keep a full update available. The feed selects the delta only for the matching source build number. Other older builds receive the full package. Both the current and target build numbers must follow the project's UTC timestamp convention. The feed rejects wipe and downgrade metadata. Updater downloads through its own TLS configuration with resume support because the system streaming installer does not share the app's private CA.

Check the endpoint at `https://HOST:8443/experimental/instantnoodlep/unofficial/BUILD_NUMBER` using the private CA, then refresh System updates on the phone over Wi-Fi or WireGuard. Android must report a validated internet connection even if the local server is reachable. Updater checks weekly by default. Refresh manually to test a new release immediately.

Removing a channel does not retract a release already cached by Updater. Publish a newer fixed build to replace it. If a delta fails because the source partitions changed, import the verified full ZIP locally or publish the release without `delta.zip`, restart the feed and refresh Updater. There is no automatic retry with the full package.
