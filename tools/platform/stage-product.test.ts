import { afterEach, beforeEach, expect, test } from "bun:test";
import {
  chmodSync,
  copyFileSync,
  existsSync,
  linkSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  renameSync,
  rmSync,
  statSync,
  symlinkSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";

const source = "src/org/jesusos/assistant/Main.java";
const hook = "vendor/lineage/config/common.mk";
const bp =
  'android_app { name: "JesusAssistant", srcs: ["src/**/*.java"], product_specific: true, }';
const xml =
  '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="org.jesusos.assistant"><application /></manifest>';
let root: string,
  cwd: string,
  app: string,
  script: string,
  evidence: string,
  staged: string;

function file(path: string, content = "fixture") {
  mkdirSync(dirname(path), { recursive: true });
  writeFileSync(path, content);
}

function run(action: string, destination = evidence, prefix: string[] = []) {
  return Bun.spawnSync([...prefix, "bash", script, action, destination], {
    cwd,
    env: { PATH: "/usr/bin:/bin" },
  });
}

function success(action: string) {
  const result = run(action);
  expect(result.exitCode, result.stderr.toString()).toBe(0);
  return result.stdout
    .toString()
    .split("\n")[0]
    .replace("Product evidence in ", "");
}

beforeEach(() => {
  root = mkdtempSync(join(tmpdir(), "stage product-"));
  cwd = join(root, "platform");
  app = join(root, "manifest/apps/JesusAssistant");
  script = join(root, "manifest/tools/platform/stage-product.sh");
  evidence = join(root, "receipts");
  staged = join(cwd, "vendor/extra");
  mkdirSync(evidence, { mode: 0o700 });
  mkdirSync(dirname(script), { recursive: true });
  copyFileSync(join(import.meta.dir, "stage-product.sh"), script);
  file(
    join(cwd, ".repo/manifest.xml"),
    '<manifest><include name="default.xml"/></manifest>',
  );
  file(
    join(cwd, hook),
    "$(call inherit-product-if-exists, vendor/extra/product.mk)\n",
  );
  file(
    join(
      cwd,
      "vendor/lineage/build/target/product/lineage_sdk_phone_x86_64.mk",
    ),
  );
  file(join(app, "Android.bp"), bp);
  file(join(app, "AndroidManifest.xml"), xml);
  file(join(app, source), "class Main {}");
  file(join(app, "res/values/strings.xml"), "<resources/>");
});

afterEach(() => rmSync(root, { recursive: true }));

test("only accepts an explicit product partition app", () => {
  for (const entry of [
    "",
    "product_specific: false,",
    "// product_specific: true,\n",
    "/* product_specific: true, */",
  ]) {
    file(join(app, "Android.bp"), bp.replace("product_specific: true,", entry));
    const result = run("apply");
    expect(result.exitCode).not.toBe(0);
    expect(result.stderr.toString()).toContain("product_specific: true");
    expect(existsSync(staged)).toBe(false);
  }
});

test("respects the shared build lock and Soong's existing output lock", () => {
  success("apply");
  const inode = statSync(staged).ino;
  const lock = join(cwd, "out/.lock");
  expect(existsSync(lock)).toBe(false);
  file(lock, "preserve");
  for (const [flag, path, error] of [
    ["-s", "vendor", "build or staging"],
    ["-x", "out/.lock", "Soong build"],
  ]) {
    const prefix = ["flock", flag, path];
    for (const action of ["apply", "revert"]) {
      const result = run(action, evidence, prefix);
      expect(result.exitCode).not.toBe(0);
      expect(result.stderr.toString()).toContain(error);
      expect(statSync(staged).ino).toBe(inode);
    }
    expect(run("verify", evidence, prefix).exitCode).toBe(0);
  }
  success("revert");
  expect(readFileSync(lock, "utf8")).toBe("preserve");
});

test("refuses symlinked output locks", () => {
  mkdirSync(join(cwd, "out"));
  symlinkSync(join(cwd, hook), join(cwd, "out/.lock"));
  expect(run("apply").exitCode).not.toBe(0);
  expect(existsSync(staged)).toBe(false);
});

test("stages only the module sources, records hashes and gates the product and variant", () => {
  for (const path of [
    "tests/Test.java",
    "app.apk",
    "src/local.key",
    "res/values/other.java",
  ])
    file(join(app, path));
  const runDir = success("apply");
  const inventory = join(runDir, "files.sha256");
  expect(readFileSync(inventory, "utf8").trim().split("\n")).toHaveLength(5);
  expect(
    Bun.spawnSync(["sha256sum", "-c", inventory], { cwd: staged }).exitCode,
  ).toBe(0);
  expect(readFileSync(join(staged, "JesusAssistant", source), "utf8")).toBe(
    "class Main {}",
  );
  const product = "lineage_sdk_phone_x86_64";
  for (const [target, variant, expected] of [
    [product, "userdebug", "JesusAssistant"],
    [product, "user", ""],
    ["lineage_other", "userdebug", ""],
  ]) {
    const result = Bun.spawnSync(
      [
        "make",
        "-s",
        "-f",
        "-",
        "TARGET_PRODUCT=" + target,
        "TARGET_BUILD_VARIANT=" + variant,
      ],
      {
        cwd: staged,
        stdin: Buffer.from(
          'include product.mk\nall:\n\t@echo "$(PRODUCT_PACKAGES)"\n',
        ),
      },
    );
    expect(result.exitCode).toBe(0);
    expect(result.stdout.toString().trim()).toBe(expected);
  }
});

test("verify is read-only in the platform, updates preserve prior files and revert needs no app source", () => {
  success("apply");
  const inode = statSync(staged).ino;
  success("verify");
  success("apply");
  expect(statSync(staged).ino).toBe(inode);
  file(join(app, source), "class Updated {}");
  expect(run("verify").exitCode).not.toBe(0);
  expect(statSync(staged).ino).toBe(inode);
  const updated = success("apply");
  expect(statSync(join(updated, "tree")).ino).toBe(inode);
  expect(
    readFileSync(join(staged, "JesusAssistant", source), "utf8"),
  ).toContain("Updated");
  success("verify");
  renameSync(app, join(root, "detached"));
  const retired = success("revert");
  expect(existsSync(staged)).toBe(false);
  expect(
    readFileSync(join(retired, "retired/JesusAssistant", source), "utf8"),
  ).toContain("Updated");
});

test("never adopts an existing directory, even if its bytes match a previous stage", () => {
  success("apply");
  const previous = join(root, "original");
  renameSync(staged, previous);
  expect(Bun.spawnSync(["cp", "-a", previous, staged]).exitCode).toBe(0);
  for (const action of ["apply", "verify", "revert"])
    expect(run(action).exitCode).not.toBe(0);
  expect(existsSync(join(staged, "product.mk"))).toBe(true);
});

for (const kind of [
  "edit",
  "addition",
  "directory",
  "symlink",
  "hardlink",
  "receipt",
]) {
  test("preserves user files on " + kind + " changes", () => {
    success("apply");
    const input = join(staged, "JesusAssistant", source);
    if (kind === "edit") file(input, "private change");
    if (kind === "addition") file(join(staged, "extra.txt"));
    if (kind === "directory") mkdirSync(join(staged, "empty"), { mode: 0o700 });
    if (kind === "symlink") symlinkSync(app, join(staged, "linked"));
    if (kind === "hardlink") linkSync(input, join(root, "copy"));
    if (kind === "receipt") {
      const receipt = readdirSync(evidence).find((name) =>
        name.startsWith("managed-"),
      )!;
      renameSync(join(evidence, receipt), join(root, "receipt"));
    }
    const inode = statSync(staged).ino;
    for (const action of ["verify", "apply", "revert"])
      expect(run(action).exitCode).not.toBe(0);
    expect(statSync(staged).ino).toBe(inode);
    if (kind === "edit")
      expect(readFileSync(input, "utf8")).toBe("private change");
  });
}

test("refuses symlinks in source, destination and evidence, including dangling links", () => {
  symlinkSync(join(root, "missing"), staged);
  expect(run("apply").exitCode).not.toBe(0);
  renameSync(staged, join(root, "dangling"));
  const alias = join(root, "alias");
  symlinkSync(evidence, alias);
  expect(run("apply", alias).exitCode).not.toBe(0);
  symlinkSync(join(app, source), join(app, "src/Other.java"));
  expect(run("apply").exitCode).not.toBe(0);
  expect(existsSync(staged)).toBe(false);
});

test("rejects handset manifests, missing hooks, fixture modules and unsafe evidence", () => {
  expect(run("apply", app).exitCode).not.toBe(0);
  chmodSync(evidence, 0o755);
  expect(run("apply").exitCode).not.toBe(0);
  chmodSync(evidence, 0o700);
  file(
    join(app, "AndroidManifest.xml"),
    xml.replace("<application", '<application android:testOnly="true"'),
  );
  expect(run("apply").exitCode).not.toBe(0);
  file(join(app, "AndroidManifest.xml"), xml);
  file(
    join(app, "Android.bp"),
    bp.replace("android_app", "android_test_helper_app"),
  );
  expect(run("apply").exitCode).not.toBe(0);
  file(join(app, "Android.bp"), bp);
  file(
    join(cwd, ".repo/manifest.xml"),
    '<manifest><include name="instantnoodlep.xml"/></manifest>',
  );
  expect(run("apply").exitCode).not.toBe(0);
  file(
    join(cwd, ".repo/manifest.xml"),
    '<manifest><include name="default.xml"/></manifest>',
  );
  file(join(cwd, hook), "# hook removed");
  expect(run("apply").exitCode).not.toBe(0);
  expect(existsSync(staged)).toBe(false);
});

test("ARM64 requires an explicit matching OnePlus manifest and only selects its userdebug build", () => {
  const target = "lineage_instantnoodlep";
  file(join(cwd, "device/oneplus/instantnoodlep", target + ".mk"));
  const stage = (arch: string) =>
    run("apply", evidence, ["env", "JESUSOS_ARCH=" + arch]);
  expect(stage("arm64").exitCode).not.toBe(0);
  file(
    join(cwd, ".repo/manifest.xml"),
    '<manifest><include name="instantnoodlep.xml"/></manifest>',
  );
  expect(stage("arm").exitCode).not.toBe(0);
  expect(stage("x86_64").exitCode).not.toBe(0);
  expect(stage("arm64").exitCode).toBe(0);
  const mk = readFileSync(join(staged, "product.mk"), "utf8");
  expect(mk).toContain("ifeq ($(TARGET_PRODUCT),lineage_instantnoodlep)");
  expect(mk).toContain("ifeq ($(TARGET_BUILD_VARIANT),userdebug)");
  expect(mk).not.toContain("lineage_sdk_phone_x86_64");
});
