# JesusOS for OnePlus 8 Pro

This branch builds Arch Linux ARM for the OnePlus 8 Pro (`instantnoodlep`). It combines [OmaMobile](https://github.com/omamobile/omamobile), [the OnePlus port](https://github.com/inumineq/omamobile-instantnoodlep) and a patched mainline Linux kernel. The previous LineageOS implementation is available at [e90db5d](https://github.com/Technet99m/JesusOS/tree/e90db5d).

**The initial RAM test on IN2020 confirmed 1440×3168 display output, touch events, Wi-Fi scanning and automatic return to JesusOS L.** Charging behavior and graphics acceleration still need testing. Use only the RAM test for initial hardware evaluation. The full desktop root expects exclusive use of the phone's shared `userdata` partition. Installing it would destroy Android data on both slots. No command here boots or flashes a device.

## RAM hardware test

The first test uses an Arch ARM shell, Wi-Fi utilities and firmware in the boot image, with BusyBox and Dropbear from the port's signed Alpine rescue environment. It has no desktop. The kernel omits the UFS host and SCSI disk drivers. Its board tree disables UFS and remote processors. PID 1 mounts only kernel and RAM filesystems, starts key-only SSH over USB NCM, and requests a normal reboot after five minutes. No disk discovery, filesystem growth, slot selection, partition mounts, NFS or root handoff run here.

Build on an Arch Linux host with Git, make, Clang and LLD 23.1.3, LLVM tools, bc, bison, flex, OpenSSL, libelf, Python, curl, cpio, gzip, zstd, bsdtar, dtc, kmod, OpenSSH and the [AOSP boot image tools](https://android.googlesource.com/platform/system/tools/mkbootimg/+/refs/tags/android-15.0.0_r1/). Keep the two Python tools and the gki directory together. Use a new output directory outside this checkout. The port requires a fresh kernel output and supports an explicit `--allow-toolchain-mismatch` flag for local builds.

```bash
export JESUSOS_OUT="$HOME/.cache/jesusos-ram"
export JESUSOS_DTBO=/absolute/path/to/matching/lineage/dtbo.img
export JESUSOS_SSH_KEY="$HOME/.ssh/id_ed25519.pub"
export MKBOOTIMG=/absolute/path/to/mkbootimg.py
arch/build probe-kernel
arch/build probe
```

The builder selects the unique overlay with board selector 0x4d63 and PCB range 0–0x38. Entry numbers vary between ROMs. It enforces the port's estimated kernel size ceiling, unpacks the finished image, compares the payloads, applies the overlay with fdtoverlay and also uses ufdt_apply_overlay if installed. The verified-probe file points to the output directory. Keep the build workspace private. Only the public SSH key enters the image.

### Recovery before testing

Verify the exact model, installed ROM and selected DTBO against the saved build, the unlocked bootloader, the current slot and successful, unbootable and retry flags for **both** slots. Confirm that the current LineageOS slot is successful and bootable. Verify a separate personal-data backup, matching boot and recovery images and ROM checksums, and a known route back to LineageOS through the physical buttons and bootloader. A ROM archive does not back up personal data. Never unlock the bootloader as part of this test.

The normal exit is a reboot to the unchanged active LineageOS slot. If Linux hangs, the [port's RAM runbook](https://github.com/inumineq/omamobile-instantnoodlep/blob/b93a72f9f886cef10073952277a922e9429e06b3/docs/runbooks/M1-RAM-RUNBOOK.md) describes holding Power and Volume Up for 10–30 seconds. [LineageOS lists both volume buttons and Power](https://github.com/LineageOS/lineage_wiki/blob/main/_data/devices/instantnoodlep.yml) for entering the bootloader from power-off. Confirm these on the actual handset first. If a RAM boot is refused, stop and restart the bootloader before any further attempt. The port observed a second attempt in the same session marking a slot unbootable. Compare both slots again before returning to LineageOS. Stop if flags changed. Do not switch slots, flash a partition or wipe data to recover from a refusal.

After a separately authorized RAM boot, the display should show a test banner and touch events. With the host USB network interface on 172.16.42.2/24, the phone accepts USB SSH at 172.16.42.1. Verify the ephemeral host key for that session. Check the following while attended.

- Confirm there are no SCSI disks or internal mounts in the kernel's block and mount lists.
- Check panel output and press, drag and release. `probe touch` shows 24-byte input events. Type 0001 and code 014a indicate BTN_TOUCH. Verify both 1 and 0.
- Run `probe report` for panel state, battery and charging telemetry and wireless interfaces. Check temperature and current over time. Stop on unusual heating or an unstable supply. The test does not set charging limits.
- Run `probe wifi` to count visible access points with a passive scan. Association, throughput and suspend need separate tests.

### Power and graphics diagnostics

Capture `/run/power.log` over USB before the five-minute restart. Each sample records uptime, the gauge and USB supply separately, and the hottest thermal zone. Compare battery current and voltage with USB input current, limits and health. The charger can report Charging while the gauge measures zero current. Run the plain probe first to establish a baseline without desktop load.

For a separate graphics test, use an unpacked pristine ARM root from the desktop build and the three matching vendor files listed in `arch/probe/gpu.sha256`. Keep firmware and output private. Reuse the RAM build directory and its environment.

```bash
arch/probe/bundle /absolute/path/to/pristine-root "$JESUSOS_OUT/graphics"
export JESUSOS_GPU_DIR=/absolute/path/to/vendor-firmware
export JESUSOS_DESKTOP="$JESUSOS_OUT/graphics/desktop.tar.gz"
arch/build probe
```

The boot image pins the archive size and SHA-256. After a separately authorized RAM boot, check `probe diagnostics`, then stream the archive to `probe desktop` on standard input over authenticated USB SSH within the first 150 seconds. The temporary desktop uses a fresh user, loopback networking and a 4 GiB RAM filesystem. It starts the mobile shell, swipe handler and on-screen keyboard. This archive omits the T3 runtime, browser and Telegram. The restart timer continues during transfer and extraction.

Check `probe diagnostics` again for firmware errors, Hyprland's renderer and open DRM devices. Look for Adreno 650 or FD650. A render node alone cannot confirm acceleration. LLVMpipe and softpipe are software renderers. Verify DSI-1, swipe up to reveal the welcome screen, open the launcher with two fingers and test typing in the terminal before the automatic restart.

## Full Arch desktop

Use a **different** build directory. The desktop build additionally needs makepkg, base-devel, GnuPG, repo-add, Docker with ARM64 execution, desktop-file-utils, squashfs-tools, Node and the asar CLI from @electron/asar 4.0.1.

```bash
export JESUSOS_OUT="$HOME/.cache/jesusos-desktop"
arch/build kernel
arch/build repository
arch/build image
```

The composition file points to the private build tree. Its out/instantnoodlep directory contains the signed local package repository, compressed ext4 root and manifest. Keep the local signing key private. The full image still requires owner setup, matching device firmware and a separately prepared persistent boot image. The `boot` build target enables UFS and allows writes to userdata. It is unsuitable for a temporary test.

### Quick Chat

[Maria's t3code-bin package](https://aur.archlinux.org/packages/t3code-bin) supplies T3 Code Desktop. A small Electron launch hook keeps its window hidden at login and on close, and opens a specific local or linked conversation. Quit exits the app. Desktop owns the local server. The T3 CLI and Codex CLI are installed system-wide. Sign in through T3 or use `codex login --device-auth`. Credentials are never built into the image.

- Swipe diagonally inward from either bottom corner for a fresh prompt on the phone. Meta+Shift+Space uses the focused output. Meta+Space remains the Omarchy menu. Tap the screenshot or selected text to remove either before sending.
- Mobile Quick Chat attaches selected text only when the compositor can verify which window supplied it. The simulator supports this with its Hyprland plugin. Stock phone sessions keep the screenshot and app name and omit the text because Wayland does not identify the source window. The screenshot can still show highlighted text.
- Each new prompt starts on This phone in the home directory. Choose a project on this phone or a linked machine to change the destination. Local Quick Chats are tagged and hidden from the normal list. Use Open for full T3 controls and approvals.
- Dismiss to keep work running. Tap the count to return to a chat or use Reopen last chat. The picker is session-local. T3 owns conversation history. Follow-ups only capture new context when explicitly requested.
- Home prompts and Voice Ask send immediately. Search and dictation remain separate. Quick Chat Settings stores the provider, model and effort per shortcut. Without an override, project defaults apply. If neither exists, the shell asks on first use.
- Link machines in T3 first. For images, run `jesus-t3 link` with a separate pairing code and a trusted HTTPS origin or loopback tunnel. The bridge verifies the peer identity before upload. An upload failure keeps the draft, destination and image. Check T3 before retrying any turn whose delivery is uncertain.
- Local work requests a logind sleep inhibitor. Locking and display power remain under OmaMobile control. Linked work can continue while the phone sleeps.

Run `arch/check "$JESUSOS_OUT/kernel"` with ShellCheck, Lua, Ruff, Node, desktop-file-utils, python-mcp, python-httpx2 and python-websockets installed. With Hyprland installed, this also checks the touch configuration. The shell package runs its upstream tests during packaging.
