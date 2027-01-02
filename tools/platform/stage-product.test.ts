import { afterEach, beforeEach, expect, test } from "bun:test";
import { createHash } from "node:crypto";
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
const quickSource = "src/org/jesusos/assistant/Quick.java";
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
  copyFileSync(
    join(import.meta.dir, "native-client.py"),
    join(dirname(script), "native-client.py"),
  );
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
  file(join(app, "../QuickChat", quickSource), "class Quick {}");
});

afterEach(() => rmSync(root, { recursive: true }));

function mobileFixture(abi = "x86_64", variant = "release") {
  const apk = join(root, "mobile.apk");
  const aapt = join(root, "aapt2");
  file(
    aapt,
    `#!/bin/sh
set -eu
test "$1 $2 $4 $5" = "dump xmltree --file AndroidManifest.xml"
unzip -p "$3" AndroidManifest.xml
`,
  );
  chmodSync(aapt, 0o700);
  const result = Bun.spawnSync([
    "python3",
    "-IBc",
    `import sys, zipfile
path, abi, variant = sys.argv[1:]
with zipfile.ZipFile(path, "w") as apk:
    manifest = 'E: manifest\\n  A: package="org.jesusos.mobile"\\n  E: application\\n'
    if variant == "wrong-package":
        manifest = manifest.replace("org.jesusos.mobile", "org.jesusos.mobile.fixture")
    if variant in ("testOnly", "debuggable"):
        manifest += f"    A: android:{variant}(0x1)=true\\n"
    apk.writestr("AndroidManifest.xml", manifest)
    apk.writestr("classes.dex", "fixture")
    if variant != "no-bundle":
        apk.writestr("assets/index.android.bundle", "fixture")
    apk.writestr("lib/armeabi-v7a/libunused.so", "other ABI")
    machine = 183 if abi == "arm64-v8a" or variant == "bad-elf" else 62
    header = b"\\x7fELF\\x02\\x01" + bytes(12) + machine.to_bytes(2, "little")
    apk.writestr(f"lib/{abi}/libappmodules.so", header)
`,
    apk,
    abi,
    variant,
  ]);
  expect(result.exitCode, result.stderr.toString()).toBe(0);
  const digest = createHash("sha256").update(readFileSync(apk)).digest("hex");
  return [
    "JESUSOS_MOBILE_APK=" + apk,
    "JESUSOS_MOBILE_SHA256=" + digest,
    "JESUSOS_AAPT2=" + aapt,
  ];
}

test("mobile staging requires a pinned release and leaves a previous product intact on failure", () => {
  success("apply");
  const original = statSync(staged).ino;
  const mobile = mobileFixture();
  const check = (args: string[], message: string) => {
    const result = run("apply", evidence, ["env", ...args]);
    expect(result.exitCode).not.toBe(0);
    expect(result.stderr.toString()).toContain(message);
    expect(statSync(staged).ino).toBe(original);
  };
  check(mobile, "requires JESUSOS_LOCAL");
  const local = "JESUSOS_LOCAL=" + join(root, "runtime");
  check([local, mobile[0]], "JESUSOS_MOBILE_SHA256");
  check([local, mobile[1]], "absolute path");
  check([local, ...mobile, "JESUSOS_MOBILE_APK=mobile.apk"], "absolute path");
  check(
    [local, ...mobile, "JESUSOS_MOBILE_SHA256=" + "0".repeat(64)],
    "mismatch",
  );
  const alias = join(root, "alias.apk");
  symlinkSync(join(root, "mobile.apk"), alias);
  check([local, ...mobile, "JESUSOS_MOBILE_APK=" + alias], "symlinks");
  for (const variant of ["wrong-package", "debuggable", "testOnly"])
    check([local, ...mobileFixture("x86_64", variant)], "release application");
  check(
    [local, ...mobileFixture("x86_64", "no-bundle")],
    "index.android.bundle",
  );
  check([local, ...mobileFixture("x86_64", "bad-elf")], "native library");
  check([local, ...mobileFixture("arm64-v8a")], "lib/x86_64/libappmodules.so");
  const linked = mobileFixture();
  linkSync(join(root, "mobile.apk"), join(root, "duplicate"));
  check([local, ...linked], "unlinked");
});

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

test("refuses an input that both modules have", () => {
  file(join(app, "../QuickChat", source), "class Main {}");
  const result = run("apply");
  expect(result.exitCode).not.toBe(0);
  expect(result.stderr.toString()).toContain("Two modules have the same input");
  expect(existsSync(staged)).toBe(false);
});

test("stages only the module sources, records hashes and gates the product and variant", () => {
  for (const path of [
    "tests/Test.java",
    "app.apk",
    "src/local.key",
    "res/values/other.java",
    "res/raw/unrelated.js",
  ])
    file(join(app, path));
  file(join(app, "../QuickChat/tests/QuickTest.java"));
  const runDir = success("apply");
  expect(
    readFileSync(join(staged, "JesusAssistant", quickSource), "utf8"),
  ).toBe("class Quick {}");
  const inventory = join(runDir, "files.sha256");
  expect(readFileSync(inventory, "utf8").trim().split("\n")).toHaveLength(6);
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
  const empty = stage("arm64");
  expect(empty.exitCode).not.toBe(0);
  expect(empty.stderr.toString()).toContain("requires JESUSOS_LOCAL");
  expect(existsSync(staged)).toBe(false);
});

const template = "handset-certificate.bp.example";

function localFixture(goarch: "amd64" | "arm64") {
  const manifest = join(root, "manifest");
  const tools = join(manifest, "tools");
  const copy = (source: string) => {
    const destination = join(manifest, source);
    mkdirSync(dirname(destination), { recursive: true });
    copyFileSync(join(import.meta.dir, "../..", source), destination);
  };
  for (const path of [
    "tools/platform/handset.py",
    "tools/platform/" + template,
    "tools/platform/jesusd.rc",
    "tools/platform/runtime-policy/keys.conf",
    "tools/platform/runtime-policy/seapp_contexts",
    "tools/platform/runtime-policy/mac_permissions.xml",
    "tools/platform/runtime-policy/jesus_runtime.te",
    "tools/phone-agent/jesus_phone.te",
    "tools/phone-agent/stage.sh",
    "tools/phone-agent/build-mcp.sh",
    "apps/PhoneAgent/Android.bp",
    "apps/PhoneAgent/AndroidManifest.xml",
    "apps/PhoneAgent/permissions.txt",
    "apps/PhoneAgent/native/peer.c",
    "apps/PhoneAgent/src/org/jesusos/phoneagent/AgentService.java",
  ])
    copy(path);
  file(join(manifest, "apps/PhoneAgent/res/values/test.xml"), "<resources/>");
  for (const grid of ["4x5", "5x5"]) {
    file(
      join(
        manifest,
        "ui/home/overlay/packages/apps/Launcher3/res/xml/default_workspace_" +
          grid +
          ".xml",
      ),
    );
  }
  // Isolate product selection from the separate full runtime inventory check.
  for (const helper of ["jesusd", "t3bridge"])
    mkdirSync(join(tools, "local-agent", helper), { recursive: true });
  file(
    join(tools, "local-agent/product.py"),
    "import pathlib, sys\npathlib.Path(sys.argv[2]).mkdir()\n",
  );
  file(join(root, "go"), `#!/bin/sh\ntest "$GOARCH" = ${goarch}\n`);
  chmodSync(join(root, "go"), 0o700);
  return [
    "env",
    "PATH=" + root + ":/usr/bin:/bin",
    "JESUSOS_LOCAL=" + join(root, "runtime"),
  ];
}

test("emulator userdebug includes the pinned mobile APK with the assistant signer", () => {
  const local = localFixture("amd64");
  file(
    join(
      root,
      "manifest/ui/ask/overlay/packages/apps/Aperture/app/src/main/res/values/jesusos_camera.xml",
    ),
  );
  const env = [...local, ...mobileFixture()];
  const result = run("apply", evidence, env);
  expect(result.exitCode, result.stderr.toString()).toBe(0);
  expect(existsSync(join(staged, "Ardia"))).toBe(false);
  expect(existsSync(join(staged, "FDroid"))).toBe(false);
  expect(existsSync(join(staged, "overlay-home/frameworks"))).toBe(false);
  const bp = readFileSync(join(staged, "JesusMobile/Android.bp"), "utf8");
  expect(bp).toContain("android_app_import {");
  expect(bp).toContain('certificate: "testkey"');
  expect(bp).toContain("product_specific: true");
  expect(bp).not.toContain("presigned");
  const apk = join(staged, "JesusMobile/JesusMobile.apk");
  expect(readFileSync(apk)).toEqual(readFileSync(join(root, "mobile.apk")));
  for (const [target, variant, expected] of [
    ["lineage_sdk_phone_x86_64", "userdebug", "JesusMobile"],
    ["lineage_sdk_phone_x86_64", "user", ""],
    ["lineage_instantnoodlep", "userdebug", ""],
  ]) {
    const packages = Bun.spawnSync(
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
          'include product.mk\nall:\n\t@echo "$(filter JesusMobile,$(PRODUCT_PACKAGES))"\n',
        ),
      },
    );
    expect(packages.exitCode).toBe(0);
    expect(packages.stdout.toString().trim()).toBe(expected);
  }
  expect(run("verify", evidence, env).exitCode).toBe(0);
  expect(run("verify", evidence, local).exitCode).not.toBe(0);
  file(join(root, "mobile.apk"), "changed");
  expect(run("verify", evidence, env).exitCode).not.toBe(0);
  file(apk, "local change");
  expect(run("apply", evidence, local).exitCode).not.toBe(0);
  expect(readFileSync(apk, "utf8")).toBe("local change");
});

test("handset apps and SELinux use a dedicated signer and reject public keys", () => {
  const local = localFixture("arm64");
  const mobile = mobileFixture("arm64-v8a");
  const keys = join(cwd, "vendor/lineage-priv/keys/jesusos");
  const security = join(cwd, "build/make/target/product/security");
  const name = "jesusos_client";
  const pub = join(keys, name + ".x509.pem");
  const priv = join(keys, name + ".pk8");
  file(join(cwd, "device/oneplus/instantnoodlep/lineage_instantnoodlep.mk"));
  file(
    join(cwd, ".repo/manifest.xml"),
    '<manifest><include name="instantnoodlep.xml"/></manifest>',
  );
  const arm = (action = "apply") =>
    run(action, evidence, [...local, ...mobile, "JESUSOS_ARCH=arm64"]);
  expect(arm().stderr.toString()).toContain(
    "private handset signing directory",
  );
  mkdirSync(keys, { recursive: true, mode: 0o700 });
  mkdirSync(security, { recursive: true });
  copyFileSync(join(dirname(script), template), join(keys, "Android.bp"));
  const disposable = () => {
    const result = Bun.spawnSync([
      "openssl",
      "req",
      "-x509",
      "-newkey",
      "ec",
      "-pkeyopt",
      "ec_paramgen_curve:prime256v1",
      "-nodes",
      "-subj",
      "/CN=Fixture",
      "-days",
      "1",
      "-keyout",
      priv,
      "-out",
      pub,
    ]);
    expect(result.exitCode).toBe(0);
    chmodSync(priv, 0o600);
  };
  disposable();
  copyFileSync(pub, join(security, "testkey.x509.pem"));
  expect(arm().stderr.toString()).toContain("Public Android signing keys");
  const reissued = Bun.spawnSync([
    "openssl",
    "req",
    "-new",
    "-x509",
    "-key",
    priv,
    "-subj",
    "/CN=Reissued",
    "-days",
    "1",
    "-out",
    pub,
  ]);
  expect(reissued.exitCode).toBe(0);
  expect(readFileSync(pub, "utf8")).not.toBe(
    readFileSync(join(security, "testkey.x509.pem"), "utf8"),
  );
  expect(arm().stderr.toString()).toContain("Public Android signing keys");
  file(pub, readFileSync(pub, "utf8").repeat(2));
  expect(arm().stderr.toString()).toContain("one public X.509 certificate");
  file(join(keys, "Android.bp"), "android_app_certificate {}");
  expect(arm().stderr.toString()).toContain(
    "unmodified handset certificate module",
  );
  copyFileSync(join(dirname(script), template), join(keys, "Android.bp"));
  expect(existsSync(staged)).toBe(false);
  disposable();
  chmodSync(priv, 0o644);
  expect(arm().stderr.toString()).toContain("owner-only");
  chmodSync(priv, 0o600);
  const browser = "Ardia-1.1.5.apk";
  const input = join(root, "runtime", browser);
  const digest = createHash("sha256").update("signed fixture").digest("hex");
  file(join(dirname(script), "ardia.sha256"), `${digest}  ${browser}\n`);
  expect(arm().stderr.toString()).toContain(browser);
  file(input, "different release");
  expect(arm().exitCode).not.toBe(0);
  expect(existsSync(staged)).toBe(false);
  file(input, "signed fixture");
  const store = "org.fdroid.fdroid_2000053.apk";
  const storeInput = join(root, "runtime", store);
  const storeDigest = createHash("sha256")
    .update("store fixture")
    .digest("hex");
  file(join(dirname(script), "fdroid.sha256"), `${storeDigest}  ${store}\n`);
  expect(arm().stderr.toString()).toContain(store);
  file(storeInput, "different release");
  expect(arm().exitCode).not.toBe(0);
  expect(existsSync(staged)).toBe(false);
  file(storeInput, "store fixture");
  const result = arm();
  expect(result.exitCode, result.stderr.toString()).toBe(0);
  const mk = readFileSync(join(staged, "product.mk"), "utf8");
  expect(mk).toContain("ifeq ($(TARGET_PRODUCT),lineage_instantnoodlep)");
  expect(mk).toContain("ifeq ($(TARGET_BUILD_VARIANT),userdebug)");
  expect(mk).not.toContain("lineage_sdk_phone_x86_64");
  expect(mk).toContain("lineage_instantnoodlep-userdebug");
  expect(mk).toContain("PRODUCT_PACKAGES += JesusRuntime");
  expect(mk).toContain("PRODUCT_PACKAGES += JesusPhoneAgent");
  expect(mk).toContain("PRODUCT_PACKAGES += Ardia");
  expect(mk).toContain("PRODUCT_PACKAGES += FDroid");
  const storeModule = readFileSync(join(staged, "FDroid/Android.bp"), "utf8");
  expect(storeModule).toContain('name: "FDroid"');
  expect(storeModule).toContain(`apk: "${store}"`);
  expect(storeModule).toContain("product_specific: true");
  expect(storeModule).toContain("preprocessed: true");
  expect(storeModule).not.toContain("certificate:");
  expect(storeModule).not.toContain("privileged: true");
  expect(readFileSync(join(staged, "FDroid", store), "utf8")).toBe(
    "store fixture",
  );
  const browserModule = readFileSync(join(staged, "Ardia/Android.bp"), "utf8");
  expect(browserModule).toContain(`apk: "${browser}"`);
  expect(browserModule).toContain("preprocessed: true");
  expect(browserModule).not.toContain("certificate:");
  expect(readFileSync(join(staged, "Ardia", browser), "utf8")).toBe(
    "signed fixture",
  );
  const browserConfig = join(
    staged,
    "overlay-home/frameworks/base/core/res/res/values/jesusos_browser.xml",
  );
  expect(readFileSync(browserConfig, "utf8")).toContain(
    'name="config_defaultBrowser" translatable="false">com.ardia.browser.android</string>',
  );
  expect(mk).toContain("PRODUCT_PACKAGES += JesusMobile");
  expect(mk).toContain(
    "PRODUCT_PRIVATE_SEPOLICY_DIRS += vendor/extra/runtime-policy",
  );
  expect(existsSync(join(staged, "overlay-home/packages/apps/Aperture"))).toBe(
    false,
  );
  for (const app of ["JesusAssistant", "JesusPhoneAgent", "JesusMobile"]) {
    expect(readFileSync(join(staged, app, "Android.bp"), "utf8")).toContain(
      'certificate: ":jesusos_client"',
    );
  }
  const controller = readFileSync(
    join(staged, "JesusPhoneAgent/Android.bp"),
    "utf8",
  ).split("cc_library_shared {")[0];
  expect(controller).toContain('jni_libs: ["libjesus_phone_peer"]');
  expect(controller).toContain("jni_uses_platform_apis: true");
  expect(controller).toContain("use_embedded_native_libs: true");
  const policy = readFileSync(join(staged, "runtime-policy/keys.conf"), "utf8");
  expect(policy).toContain(
    "USERDEBUG : vendor/lineage-priv/keys/jesusos/jesusos_client.x509.pem",
  );
  expect(policy).not.toContain("testkey");
  expect(arm("verify").exitCode).toBe(0);
  const vpn = join(root, "Live.apk");
  const wgKeys = join(cwd, "vendor/lineage-priv/keys/wireguard");
  mkdirSync(wgKeys, { mode: 0o700 });
  file(
    join(wgKeys, "Android.bp"),
    readFileSync(join(keys, "Android.bp"), "utf8").replaceAll(
      name,
      "jesusos_wg",
    ),
  );
  const wgPub = join(wgKeys, "jesusos_wg.x509.pem");
  const wgPriv = join(wgKeys, "jesusos_wg.pk8");
  copyFileSync(pub, wgPub);
  copyFileSync(priv, wgPriv);
  const liveFixture = (variant: string) => {
    const result = Bun.spawnSync([
      "python3",
      "-IBc",
      `import sys, zipfile
path, variant = sys.argv[1:]
with zipfile.ZipFile(path, "w") as apk:
    manifest = 'E: manifest\\n  A: package="org.jesusos.wgmanager"\\n  E: application\\n    A: android:testOnly(0x1)=true\\n    A: android:extractNativeLibs(0x2)=false\\n    E: activity\\n      A: android:name(0x3)=".LiveActivity"\\n'
    if variant == "wrong-package":
        manifest = manifest.replace("wgmanager", "other")
    apk.writestr("AndroidManifest.xml", manifest)
    apk.writestr("classes.dex", "fixture")
    machine = 62 if variant == "x86" else 183
    header = b"\\x7fELF\\x02\\x01" + bytes(10) + b"\\x03\\x00" + machine.to_bytes(2, "little")
    apk.writestr("lib/arm64-v8a/libwg.so", header, compress_type=8 if variant == "compressed" else 0)
`,
      vpn,
      variant,
    ]);
    expect(result.exitCode).toBe(0);
    return [
      "JESUSOS_WG_APK=" + vpn,
      "JESUSOS_WG_SHA256=" +
        createHash("sha256").update(readFileSync(vpn)).digest("hex"),
    ];
  };
  const stageHandset = (args: string[], action = "apply") =>
    run(action, evidence, [...local, ...mobile, "JESUSOS_ARCH=arm64", ...args]);
  expect(stageHandset(liveFixture("valid")).stderr.toString()).toContain(
    "separate signing identity",
  );
  disposable();
  for (const variant of ["compressed", "wrong-package", "x86"])
    expect(stageHandset(liveFixture(variant)).exitCode).not.toBe(0);
  const wg = liveFixture("valid");
  expect(stageHandset([wg[0]]).exitCode).not.toBe(0);
  expect(
    stageHandset([...wg, "JESUSOS_WG_SHA256=" + "0".repeat(64)]).exitCode,
  ).not.toBe(0);
  expect(existsSync(join(staged, "JesusWireGuard"))).toBe(false);
  const imported = stageHandset(wg);
  expect(imported.exitCode, imported.stderr.toString()).toBe(0);
  expect(
    readFileSync(join(staged, "JesusWireGuard/Android.bp"), "utf8"),
  ).toContain('certificate: ":jesusos_wg"');
  expect(readFileSync(join(staged, "product.mk"), "utf8")).toContain(
    "PRODUCT_PACKAGES += JesusWireGuard",
  );
  expect(stageHandset(wg, "verify").exitCode).toBe(0);
  const relay = join(root, "Relay.apk");
  const relayKeys = join(cwd, "vendor/lineage-priv/keys/relay");
  mkdirSync(relayKeys, { mode: 0o700 });
  file(
    join(relayKeys, "Android.bp"),
    readFileSync(join(keys, "Android.bp"), "utf8").replaceAll(
      name,
      "jesusos_relay",
    ),
  );
  const relayPub = join(relayKeys, "jesusos_relay.x509.pem");
  copyFileSync(wgPub, relayPub);
  expect(stageHandset(wg, "verify").stderr.toString()).toContain(
    "WireGuard requires a separate signing identity",
  );
  copyFileSync(pub, relayPub);
  copyFileSync(priv, join(relayKeys, "jesusos_relay.pk8"));
  const relayFixture = (variant = "valid") => {
    const result = Bun.spawnSync([
      "python3",
      "-IBc",
      `import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "w") as apk:
    manifest = 'E: manifest\\n  A: package="org.jesusos.relay"\\n  E: application\\n'
    variant = sys.argv[2]
    if variant == "wrong-package":
        manifest = manifest.replace("jesusos.relay", "telegram.messenger")
    elif variant in ("testOnly", "debuggable", "sharedUserId"):
        manifest += f"    A: android:{variant}(0x1)=true\\n"
    apk.writestr("AndroidManifest.xml", manifest)
    apk.writestr("classes.dex", "fixture")
    machine = 62 if variant == "x86" else 183
    header = b"\\x7fELF\\x02\\x01" + bytes(10) + b"\\x03\\x00" + machine.to_bytes(2, "little")
    apk.writestr("lib/arm64-v8a/libtmessages.49.so", header)
    if variant != "missing":
        apk.writestr("lib/arm64-v8a/libtwidget.so", header, compress_type=8 if variant == "compressed" else 0)
`,
      relay,
      variant,
    ]);
    expect(result.exitCode).toBe(0);
    return [
      "JESUSOS_RELAY_APK=" + relay,
      "JESUSOS_RELAY_SHA256=" +
        createHash("sha256").update(readFileSync(relay)).digest("hex"),
    ];
  };
  expect(stageHandset(relayFixture()).stderr.toString()).toContain(
    "Telex requires a separate signing identity",
  );
  disposable();
  for (const variant of [
    "wrong-package",
    "debuggable",
    "testOnly",
    "sharedUserId",
    "x86",
    "compressed",
    "missing",
  ]) {
    expect(stageHandset(relayFixture(variant)).exitCode).not.toBe(0);
  }
  const messenger = relayFixture();
  expect(stageHandset([messenger[0]]).exitCode).not.toBe(0);
  expect(
    stageHandset([...messenger, "JESUSOS_RELAY_SHA256=" + "0".repeat(64)])
      .exitCode,
  ).not.toBe(0);
  const combined = stageHandset([...wg, ...messenger]);
  expect(combined.exitCode, combined.stderr.toString()).toBe(0);
  const bp = readFileSync(join(staged, "JesusRelay/Android.bp"), "utf8");
  expect(bp).toContain('certificate: ":jesusos_relay"');
  expect(bp).not.toContain("privileged:");
  expect(readFileSync(join(staged, "product.mk"), "utf8")).toContain(
    "PRODUCT_PACKAGES += JesusRelay",
  );
  expect(stageHandset([...wg, ...messenger], "verify").exitCode).toBe(0);
  expect(arm("verify").exitCode).not.toBe(0);
  expect(arm().exitCode).toBe(0);
  disposable();
  expect(arm("verify").exitCode).not.toBe(0);
}, 40000);
