import { expect, test } from "bun:test";
import {
  cpSync,
  existsSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  symlinkSync,
  unlinkSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const helper = join(import.meta.dir, "../phone-agent/stage.sh");

function fixture(run: (stage: string) => void) {
  const stage = mkdtempSync(join(tmpdir(), "phone-stage-"));
  try {
    cpSync(
      join(import.meta.dir, "runtime-policy"),
      join(stage, "runtime-policy"),
      { recursive: true },
    );
    writeFileSync(
      join(stage, "product.mk"),
      "PRODUCT_PACKAGES += JesusRuntime\n",
    );
    run(stage);
  } finally {
    rmSync(stage, { recursive: true });
  }
}

test("stage only the product controller and assign its socket domain to the signed package", () => {
  fixture((stage) => {
    const result = Bun.spawnSync(["bash", helper, stage]);
    expect(result.exitCode, result.stderr.toString()).toBe(0);
    const read = (path: string) => readFileSync(join(stage, path), "utf8");
    expect(read("product.mk")).toContain(
      "lineage_sdk_phone_x86_64-userdebug)\nPRODUCT_PACKAGES += JesusPhoneAgent",
    );
    const module = "JesusPhoneAgent/";
    expect(read(module + "native/peer.c")).toContain("SO_PEERSEC");
    expect(read(module + "AndroidManifest.xml")).not.toContain(
      "DecisionProvider",
    );
    expect(existsSync(join(stage, module, "lab"))).toBe(false);
    expect(existsSync(join(stage, module, "tests"))).toBe(false);
    const policy = "runtime-policy/";
    const signers = read(policy + "mac_permissions.xml");
    expect(signers).toContain("org.jesusos.assistant");
    expect(signers).toMatch(
      /<package name="org\.jesusos\.phoneagent">\s*<seinfo value="jesus_phone"/,
    );
    expect(read(policy + "seapp_contexts")).toContain(
      "seinfo=jesus_phone name=org.jesusos.phoneagent domain=jesus_phone",
    );
    expect(read(policy + "jesus_phone.te")).toContain(
      "allow jesus_runtime jesus_phone:unix_stream_socket connectto;",
    );
    expect(Bun.spawnSync(["bash", helper, stage]).exitCode).not.toBe(0);
  });
});

test("stage only the reviewed permissions and no other way in", () => {
  fixture((stage) => {
    const result = Bun.spawnSync(["bash", helper, stage]);
    expect(result.exitCode, result.stderr.toString()).toBe(0);
    const read = (path: string) => readFileSync(join(stage, path), "utf8");
    const manifest = read("JesusPhoneAgent/AndroidManifest.xml");
    expect(manifest.match(/<uses-permission[^>]*>/g)).toEqual(
      [
        "WRITE_SETTINGS",
        "ACCESS_WIFI_STATE",
        "CHANGE_WIFI_STATE",
        "BLUETOOTH_CONNECT",
        "ACCESS_NOTIFICATION_POLICY",
        "REQUEST_INSTALL_PACKAGES",
        "REQUEST_DELETE_PACKAGES",
      ].map(
        (name) =>
          `<uses-permission android:name="android.permission.${name}" />`,
      ),
    );
    expect(manifest).toMatch(
      /android:name="\.ConsentActivity" android:exported="false"/,
    );
    expect(manifest).toContain('android:persistent="true"');
    expect(read("runtime-policy/jesus_phone.te")).toContain(
      "neverallow { domain -jesus_runtime -jesus_phone -adbd -runas_app userdebug_or_eng(`-su') } jesus_phone:unix_stream_socket connectto;",
    );
  });
});

test("refuse a controller with wider access than the settings endpoint needs", () => {
  const permission = "<uses-permission android:name=";
  const changes: [string, string, string, string][] = [
    [
      "AndroidManifest.xml",
      permission,
      permission + '"android.permission.INTERNET" />' + permission,
      "may request only",
    ],
    ["AndroidManifest.xml", "WRITE_SETTINGS", "REBOOT", "may request only"],
    ["AndroidManifest.xml", ' android:persistent="true"', "", "persistent"],
    [
      "AndroidManifest.xml",
      "android:versionCode=",
      'android:sharedUserId="android.uid.system" android:versionCode=',
      "own UID",
    ],
    [
      "Android.bp",
      "android_app {",
      "android_app {\n    privileged: true,",
      "ordinary product app",
    ],
  ];
  for (const [file, before, after, message] of changes)
    fixture((stage) => {
      const root = join(stage, "source");
      const app = join(root, "apps/PhoneAgent");
      const tools = join(root, "tools/phone-agent");
      cpSync(join(import.meta.dir, "../../apps/PhoneAgent"), app, {
        recursive: true,
      });
      for (const name of ["stage.sh", "jesus_phone.te"])
        cpSync(join(helper, "..", name), join(tools, name));
      const source = readFileSync(join(app, file), "utf8");
      expect(source).toContain(before);
      writeFileSync(join(app, file), source.replace(before, after));
      const result = Bun.spawnSync(["bash", join(tools, "stage.sh"), stage]);
      expect(result.exitCode).not.toBe(0);
      expect(result.stderr.toString()).toContain(message);
      expect(readFileSync(join(stage, "product.mk"), "utf8")).not.toContain(
        "JesusPhoneAgent",
      );
    });
});

test("reject linked policy inputs before modifying the staged tree", () => {
  fixture((stage) => {
    const path = join(stage, "runtime-policy/seapp_contexts");
    unlinkSync(path);
    symlinkSync("../product.mk", path);
    expect(Bun.spawnSync(["bash", helper, stage]).exitCode).not.toBe(0);
    expect(existsSync(join(stage, "JesusPhoneAgent"))).toBe(false);
    expect(readFileSync(join(stage, "product.mk"), "utf8")).toBe(
      "PRODUCT_PACKAGES += JesusRuntime\n",
    );
  });
});
