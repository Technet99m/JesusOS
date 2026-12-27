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
