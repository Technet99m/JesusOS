import { join } from "node:path";
import { readFileSync } from "node:fs";
const images = [
  "system-qemu.img",
  "vendor-qemu.img",
  "ramdisk-qemu.img",
  "kernel-ranchu",
];

export async function sha256(path: string) {
  const hash = new Bun.CryptoHasher("sha256");
  for await (const chunk of Bun.file(path).stream()) hash.update(chunk);
  return hash.digest("hex");
}

export async function verifyImages(dir: string, receipt?: string) {
  const expected = new Map<string, string>();
  if (receipt) {
    const lines = readFileSync(receipt, "utf8").trimEnd().split("\n");
    for (const line of lines) {
      const row = /^([0-9a-f]{64})  ([a-z0-9.-]+)$/.exec(line);
      if (!row || !images.includes(row[2]) || expected.has(row[2]))
        throw Error("Invalid image checksum list");
      expected.set(row[2], row[1]);
    }
    if (expected.size !== images.length)
      throw Error("Incomplete image checksum list");
  }
  const result: Record<string, string> = {};
  for (const name of images) {
    const actual = await sha256(join(dir, name));
    if (receipt && expected.get(name) !== actual)
      throw Error("Image checksum mismatch for " + name);
    result[name] = actual;
  }
  return result;
}

export class GuestIdentityError extends Error {}

// Check the same kernel instance, authenticated shell, user and policy on both sides.
export async function checkLineageShell(
  command: (args: string[], ms?: number) => Promise<string>,
  boot: string,
  expectedUid: 2000 | 0 = 2000,
) {
  const result = await command(
    [
      "shell",
      "cat /proc/sys/kernel/random/boot_id && id -u && am get-current-user && getenforce && getprop ro.adb.secure && getprop ro.build.type && getprop ro.product.name && getprop ro.lineage.build.version && getprop ro.boot.qemu",
    ],
    5000,
  );
  if (
    result.split(/\s+/).join(" ") !==
    boot +
      " " +
      expectedUid +
      " 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1"
  )
    throw new GuestIdentityError("Unexpected debug guest or bridge");
}
