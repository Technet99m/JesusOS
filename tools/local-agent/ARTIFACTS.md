# Local agent executables

`artifacts.sh` downloads the pinned official x86_64 Linux builds, checks their
SHA-256, and stages them in `/root/dev/JesusOS-local/bin`. `artifacts.sh check`
only re-hashes the staged executables. It runs neither program, uses no npm
installer, and never replaces or deletes a staged file. `JESUSOS_LOCAL` overrides
the parent directory.

## Pins

|                 | T3 Code 0.1.18                                                                       | Codex CLI 0.180.0                                                                                                                                    |
| --------------- | ------------------------------------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------- |
| Release         | [pingdotgg/t3code v0.1.18](https://github.com/pingdotgg/t3code/releases/tag/v0.1.18) | [openai/codex rust-v0.180.0](https://github.com/openai/codex/releases/tag/rust-v0.180.0)                                                             |
| Archive         | `t3-0.1.18-linux-x64.tar.gz`                                                         | `codex-package-x86_64-unknown-linux-musl.tar.gz`                                                                                                     |
| Archive SHA-256 | `f0e117ca1fd9319a6161db432f99db7f51ef26d59e1efdb5dd3001eab97f75b2`                   | `2cb8bcc392ab7d5a18e767bbd7350fbd88d499ada25d6ba7baaf33dc10b70cb2`                                                                                   |
| License         | [MIT](https://github.com/pingdotgg/t3code/blob/v0.1.18/LICENSE)                      | [Apache-2.0](https://github.com/openai/codex/blob/rust-v0.180.0/LICENSE), with a [NOTICE](https://github.com/openai/codex/blob/rust-v0.180.0/NOTICE) |

The licenses above cover the projects. Bundled third-party parts keep their own;
review them before redistributing an image. The executable hashes are in
`artifacts.sh`.

The archive hashes match GitHub's release asset digests, and T3's also matches
the release's `SHA256SUMS`. The Codex archive's signature verifies against the
certificate in its `.sigstore` file, which names OpenAI's `rust-release.yml` at
`rust-v0.180.0`. That certificate's chain and transparency log entry were not
verified. The T3 `SHA256SUMS` file is unsigned.

## Layout and dependencies

Copy the whole `bin` directory (about 884 MB), not just the named executables.

- `t3` is a dynamically linked glibc program that needs its siblings `lib`,
  `client`, `node_modules` and `resource-monitor`. `t3 --version` works without
  them, so it does not prove the installation is complete.
- `codex`, `codex-code-mode-host`, `rg` and `codex-resources/bwrap` are static
  musl programs. Put `bin` on `PATH` so Codex finds `rg`. Codex uses a system
  `bwrap` if there is one, otherwise the bundled one. Its sandbox needs user
  namespaces. The voice files and `codex-exec-server` are not staged.

T3 needs `/lib64/ld-linux-x86-64.so.2`, glibc, `libstdc++.so.6` and
`libgcc_s.so.1`; `libatomic.so.1` is bundled. Highest symbol versions required:

| File                  | glibc | GLIBCXX |
| --------------------- | ----- | ------- |
| `t3`                  | 2.28  | 3.4.21  |
| `node-pty`            | 2.28  | 3.4.22  |
| `libfff_c.so`         | 2.30  | none    |
| `t3-resource-monitor` | 2.34  | none    |

Use glibc 2.34 or newer: Debian 12 qualifies, Debian 11 (2.31) does not. Android's
Bionic and a musl system such as Alpine cannot run this T3 build. The optional
Vulkan transcription backend also wants `libvulkan.so.1`.

## arm64

Both releases publish arm64 Linux builds. These are published digests only; the
archives were not downloaded, inspected or run.

| Archive                                           | SHA-256                                                            |
| ------------------------------------------------- | ------------------------------------------------------------------ |
| `t3-0.1.18-linux-arm64.tar.gz`                    | `2ca70437fa3e5ab01db0c9f97a8d4a8e9cd5f774815522816536f1ba6ed09bb5` |
| `codex-package-aarch64-unknown-linux-musl.tar.gz` | `bb96fb69894e0047233cb116a231cb14048c48245dd3a78cc4133925e5c580d8` |
