import { afterEach, beforeEach, expect, test } from "bun:test";
import {
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";

let root: string;
const certificate = "a0".repeat(32);
const apk = "trusted fixture";
const digest = new Bun.CryptoHasher("sha256").update(apk).digest("hex");

function executable(path: string, body: string) {
  const file = join(root, path);
  mkdirSync(dirname(file), { recursive: true });
  writeFileSync(file, "#!/bin/bash\nset -eu\n" + body, { mode: 0o700 });
}

beforeEach(() => {
  root = mkdtempSync(join(tmpdir(), "wg-settings-"));
  writeFileSync(join(root, "Live.apk"), apk);
  writeFileSync(join(root, "commands"), "");
  executable(
    "build-tools/35.0.0/apksigner",
    `
    [[ "$1 $2" == "verify --print-certs" && $(cat "$3") == "${apk}" ]]
    [[ $fault != unsigned ]] || exit 1
    echo 'Signer #1 certificate SHA-256 digest: ${certificate}'
    if [[ $fault == multiple ]]; then echo 'Signer #2 certificate SHA-256 digest: ${certificate}'; fi
  `,
  );
  executable(
    "build-tools/35.0.0/aapt2",
    `
    case "$2" in
      badging)
        [[ $fault != wrong-package ]] || { echo "package: name='other'"; exit; }
        echo "package: name='org.jesusos.wgmanager' versionCode='1'" ;;
      xmltree)
        echo '".LiveActivity" ".TunnelService" "org.jesusos.wgmanager.action.IMPORT_FILE"'
        if [[ $fault != old ]]; then echo '"org.jesusos.wgmanager.action.IMPORT_QR"'; fi ;;
      *) exit 1 ;;
    esac
  `,
  );
  executable(
    "platform-tools/adb",
    `
    [[ "$1 $2" == "-s emulator-5880" ]]
    shift 2
    echo "$*" >>commands
    case "$*" in
      "shell getprop ro.boot.qemu") [[ $fault == physical ]] && echo 0 || echo 1 ;;
      "shell getprop ro.product.device") echo emu64x ;;
      "shell getprop ro.build.type") echo userdebug ;;
      "shell am get-current-user") echo 10 ;;
      "shell settings --user 10 get secure jesusos_wireguard_signer_sha256")
        if [[ $fault == different ]]; then echo other
        elif [[ -f saved && $fault != readback ]]; then cat saved
        else echo null; fi ;;
      "install --user 10 -r -t "*)
        [[ $fault != install && $(cat "$6") == "${apk}" ]] ;;
      "shell settings --user 10 put secure jesusos_wireguard_signer_sha256 "*)
        echo "$8" >saved ;;
      *) exit 1 ;;
    esac
  `,
  );
});

afterEach(() => rmSync(root, { recursive: true }));

function run(fault = "") {
  const result = Bun.spawnSync(
    [
      "bash",
      join(import.meta.dir, "provision.sh"),
      fault === "serial" ? "hardware" : "emulator-5880",
      "Live.apk",
      fault === "digest" ? "0".repeat(64) : digest,
    ],
    {
      cwd: root,
      env: { PATH: "/usr/bin:/bin", TMPDIR: root, ANDROID_HOME: root, fault },
    },
  );
  return {
    status: result.exitCode,
    commands: readFileSync(join(root, "commands"), "utf8"),
  };
}

test("installs with replacement and pins the trusted file for the foreground user", () => {
  const { status, commands } = run();
  expect(status).toBe(0);
  expect(commands).toContain("install --user 10 -r -t ");
  expect(commands).toContain(
    "put secure jesusos_wireguard_signer_sha256 " + certificate,
  );
  expect(commands).not.toContain("uninstall");
  expect(run().status).toBe(0);
});

for (const fault of [
  "serial",
  "digest",
  "unsigned",
  "multiple",
  "wrong-package",
  "old",
  "physical",
  "different",
  "install",
  "readback",
]) {
  test("provisioning fails closed on " + fault, () => {
    const { status, commands } = run(fault);
    expect(status).not.toBe(0);
    if (fault !== "readback") expect(commands).not.toContain("put secure");
    if (!["install", "readback"].includes(fault))
      expect(commands).not.toContain("install ");
  });
}
