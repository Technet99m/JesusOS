import { afterAll, expect, test } from "bun:test";
import { mkdtempSync, readFileSync, rmSync, statSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { inflateSync } from "node:zlib";
import {
  aimCamera,
  cameraArgs,
  changeFrame,
  frames,
  poster,
} from "./camera-scene";

const homes: string[] = [];
function fresh() {
  const home = mkdtempSync(join(tmpdir(), "camera-scene-"));
  homes.push(home);
  return home;
}
afterAll(() => homes.forEach((home) => rmSync(home, { recursive: true })));

function pixels(path: string) {
  const data = readFileSync(path);
  expect(data.toString("latin1", 1, 4)).toBe("PNG");
  const width = data.readUInt32BE(16);
  const at = data.indexOf("IDAT");
  const rows = inflateSync(
    data.subarray(at + 4, at + 4 + data.readUInt32BE(at - 4)),
  );
  return (x: number, y: number) => {
    const i =
      Math.floor(y * width) * (1 + width * 4) + 1 + Math.floor(x * width) * 4;
    return [...rows.subarray(i, i + 4)];
  };
}

// Stands in for the emulator console and records what it was asked.
function fakeConsole(home: string, replies: Record<string, string> = {}) {
  const calls: string[][] = [];
  const command = async (args: string[]) => {
    calls.push(args);
    if (args[1] in replies) return replies[args[1]];
    return args[1] === "avd" ? `${home}/avd/phone.avd\r\nOK` : "OK";
  };
  return { calls, command };
}

test("Camera launch uses only the virtual scene and private distinct posters", () => {
  const home = fresh();
  const dir = join(home, "camera");
  expect(cameraArgs(home, [poster("444"), poster("777")])).toEqual([
    "-camera-back",
    "virtualscene",
    "-virtualscene-poster",
    `wall=${dir}/first.png`,
  ]);
  const first = pixels(join(dir, "first.png"));
  const second = pixels(join(dir, "second.png"));
  // At the center of each digit the two middle rows have opposite ink.
  expect(first(0.5, 0.5)).toEqual([255, 255, 255, 255]);
  expect(second(0.5, 0.5)).toEqual([0, 0, 0, 255]);
  expect(first(0.5, 0.55)).toEqual([0, 0, 0, 255]);
  expect(second(0.5, 0.55)).toEqual([255, 255, 255, 255]);
  expect(frames[0].number).toMatch(/^[23457]{3}$/);
  expect(frames[1].number).toMatch(/^[23457]{3}$/);
  for (let i = 0; i < 3; i++)
    expect(frames[0].number[i]).not.toBe(frames[1].number[i]);
  expect(statSync(join(dir, "first.png")).mode & 0o777).toBe(0o600);
  expect(() => cameraArgs(home)).toThrow();
});

test("Camera macro sets the pose in the emulator's record format", () => {
  const home = fresh();
  cameraArgs(home);
  const data = readFileSync(join(home, "camera/aim.macro"));
  const records: Buffer[] = [];
  for (let i = 0; i < data.length; ) {
    const end = i + 4 + data.readUInt32BE(i);
    expect(end).toBeLessThanOrEqual(data.length);
    records.push(data.subarray(i + 4, end));
    i = end;
  }
  expect(records).toHaveLength(3);
  const pose = records.slice(1).map((record) => {
    // Every nested length must cover exactly the rest of the record.
    expect(record[4]).toBe(record.length - 5);
    expect(record[8]).toBe(record.length - 9);
    expect(record[10]).toBe(record.length - 11);
    return [
      record[6],
      ...[11, 15, 19].map((i) => +record.readFloatLE(i).toFixed(3)),
    ];
  });
  expect(pose).toEqual([
    [0, -1.507, 0.32, 4.104],
    [1, 0, -150, 0],
  ]);
});

test("Camera aim and change use only the emulator console", async () => {
  const home = fresh();
  cameraArgs(home);
  const { calls, command } = fakeConsole(home);
  await aimCamera(command);
  await changeFrame(command);
  expect(calls).toEqual([
    ["emu", "avd", "path"],
    ["emu", "automation", "play", `${home}/camera/aim.macro`],
    ["emu", "avd", "path"],
    ["emu", "virtualscene-image", "wall", `${home}/camera/second.png`],
  ]);
});

test("Camera scene rejects unusable homes and console failures", async () => {
  expect(() => cameraArgs("relative")).toThrow("absolute");
  expect(() => cameraArgs("/tmp/a b")).toThrow("whitespace");
  const home = fresh();
  await expect(changeFrame(fakeConsole(home).command)).rejects.toThrow(
    "not prepared",
  );
  cameraArgs(home);
  await expect(
    changeFrame(fakeConsole(home, { avd: "NO_AVD_INFO" }).command),
  ).rejects.toThrow("not found");
  await expect(
    changeFrame(
      fakeConsole(home, { "virtualscene-image": "KO: failed" }).command,
    ),
  ).rejects.toThrow("rejected");
  await expect(
    aimCamera(fakeConsole(home, { automation: "KO: failed" }).command),
  ).rejects.toThrow("rejected");
});
