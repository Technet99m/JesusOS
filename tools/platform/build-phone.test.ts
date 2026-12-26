import { afterEach, beforeEach, expect, test } from "bun:test";
import {
  chmodSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";

const script = join(import.meta.dir, "build-phone.sh");
const webview = "external/chromium-webview/prebuilt/x86_64/webview.apk";
let root: string;
let cwd: string;

function file(path: string, contents = "fixture") {
  const full = join(cwd, path);
  mkdirSync(dirname(full), { recursive: true });
  writeFileSync(full, contents);
}

function run(fault = "", parent = "../evidence", prefix: string[] = []) {
  return Bun.spawnSync([...prefix, "bash", script, parent], {
    cwd,
    env: { PATH: cwd + "/bin:/usr/bin:/bin", JOBS: "3", FAULT: fault },
  });
}

beforeEach(() => {
  root = mkdtempSync(join(tmpdir(), "phone-build-"));
  cwd = join(root, "platform");
  file("vendor/lineage/build/target/product/lineage_sdk_phone_x86_64.mk");
  file("prebuilts/qemu-kernel/x86_64/6.12/kernel-6.12");
  file(webview, "PK fixture");
  file("bin/git", "#!/bin/bash\necho revision\n");
  file(
    "bin/repo",
    '#!/bin/bash\n[[ "$*" == "manifest -r -o "* ]] && echo "<manifest/>" > "$4"\n',
  );
  for (const cli of ["git", "repo"]) chmodSync(join(cwd, "bin", cli), 0o755);
  file(
    "build/envsetup.sh",
    `breakfast() {
      [[ "$*" == "sdk_phone_x86_64 userdebug" ]] || return 1
      [[ "$FAULT" != lunch ]] || return 0
      TARGET_PRODUCT=lineage_sdk_phone_x86_64
      TARGET_RELEASE=cp2a
      TARGET_BUILD_VARIANT=userdebug
      ANDROID_PRODUCT_OUT="$PWD/out/emu64x"
    }
    m() {
      flock -xn vendor true && return 1
      flock -sn vendor true || return 1
      echo "$*" >> calls
      [[ "$FAULT" != graph ]] || return 1
      [[ "$2" != nothing ]] || return 0
      [[ "$FAULT" != compile ]] || return 1
      mkdir -p "$ANDROID_PRODUCT_OUT"
      cd "$ANDROID_PRODUCT_OUT" || return 1
      echo test-fingerprint > "build_fingerprint-$TARGET_PRODUCT.txt"
      for f in vendor-qemu.img ramdisk-qemu.img kernel-ranchu; do echo image > "$f"; done
      [[ "$FAULT" == image ]] || echo image > system-qemu.img
    }`,
  );
});
afterEach(() => rmSync(root, { recursive: true }));

test("refuses to start during product staging", () => {
  const result = run("", "../evidence", ["flock", "-x", "vendor"]);
  expect(result.exitCode).not.toBe(0);
  expect(result.stderr.toString()).toContain("Product staging in progress");
  expect(readdirSync(cwd)).not.toContain("calls");
});

test("locks source revisions, checks graph before compile and records fingerprint", () => {
  expect(run().exitCode).toBe(0);
  expect(readFileSync(join(cwd, "calls"), "utf8")).toBe("-j3 nothing\n-j3\n");
  const dir = join(root, "evidence", readdirSync(join(root, "evidence"))[0]);
  expect(readFileSync(join(dir, "resolved.xml"), "utf8")).toContain(
    "<manifest/>",
  );
  expect(
    readFileSync(join(dir, "images.sha256"), "utf8").trim().split("\n"),
  ).toHaveLength(4);
  expect(readFileSync(join(dir, "extra.digest"), "utf8")).toBe("absent\n");
  expect(readFileSync(join(dir, "fingerprint.txt"), "utf8")).toBe(
    "test-fingerprint\n",
  );
});

for (const fault of ["lunch", "graph", "compile", "image"]) {
  test(`rejects ${fault} failure even with log capture`, () => {
    expect(run(fault).exitCode).not.toBe(0);
    if (fault === "lunch") expect(readdirSync(cwd)).not.toContain("calls");
    if (fault === "graph")
      expect(readFileSync(join(cwd, "calls"), "utf8")).toBe("-j3 nothing\n");
  });
}

test("rejects Git LFS pointers and in-tree output before building", () => {
  expect(run("", "evidence").exitCode).not.toBe(0);
  file(webview, "version https://git-lfs.github.com/spec/v1");
  expect(run().exitCode).not.toBe(0);
  expect(readdirSync(cwd)).not.toContain("calls");
});
