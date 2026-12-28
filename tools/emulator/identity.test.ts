import { expect, test } from "bun:test";
import { mkdtempSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { verifyImages } from "./identity";
test("bind the run to known images even if incremental builds reuse fingerprints", async () => {
  const dir = mkdtempSync(join(tmpdir(), "phone-hashes-"));
  const names = [
    "system-qemu.img",
    "vendor-qemu.img",
    "ramdisk-qemu.img",
    "kernel-ranchu",
  ];
  for (const name of names) writeFileSync(join(dir, name), "test");
  const receipt = join(dir, "images.sha256");
  const lines = names.map(
    (name) =>
      "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08  " +
      name,
  );
  writeFileSync(receipt, lines.join("\n") + "\n");
  expect(Object.keys(await verifyImages(dir, receipt))).toEqual(names);
  writeFileSync(join(dir, names[0]), "changed");
  await expect(verifyImages(dir, receipt)).rejects.toThrow("mismatch");
  writeFileSync(receipt, lines.slice(1).join("\n"));
  await expect(verifyImages(dir, receipt)).rejects.toThrow("Incomplete");
  writeFileSync(receipt, [...lines, lines[0]].join("\n"));
  await expect(verifyImages(dir, receipt)).rejects.toThrow("Invalid");
});
