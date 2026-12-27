// Synthetic rear camera scene for the disposable emulator. The emulator renders
// its bundled virtual room, a generated poster hangs on the room's wall, and a
// generated macro puts the virtual camera squarely in front of it. No physical
// camera is opened.

import { mkdirSync, statSync, writeFileSync } from "node:fs";
import { isAbsolute, join } from "node:path";
import { crc32, deflateSync } from "node:zlib";
import { randomInt } from "node:crypto";

type Command = (args: string[], ms?: number) => Promise<string>;

// Digits that stay distinct when small or tilted, as 5 by 7 bitmaps.
const glyphs: Record<string, string> = {
  2: "01110 10001 00001 00110 01000 10000 11111",
  3: "11110 00001 00001 01110 00001 00001 11110",
  4: "00010 00110 01010 10010 11111 00010 00010",
  5: "11111 10000 11110 00001 00001 10001 01110",
  7: "11111 00001 00010 00100 01000 01000 01000",
};

// The numbers are new in every run and differ in every position, so neither a
// guess nor an old photo can answer correctly.
function challenge() {
  const pick = (not?: string) => {
    const left = Object.keys(glyphs).filter((digit) => digit !== not);
    return left[randomInt(left.length)]!;
  };
  const first = [pick(), pick(), pick()];
  return [
    { number: first.join("") },
    { number: first.map((digit) => pick(digit)).join("") },
  ] as const;
}
export const frames = challenge();
const size = 1024;
export function poster(number: string) {
  if (!/^[23457]{3}$/.test(number)) throw Error("Unexpected poster number");
  const rows = [...number].map((digit) => glyphs[digit]!.split(" "));
  const [cellX, cellY, border] = [30, 48, 24];
  const left = (size - 17 * cellX) / 2;
  const top = (size - 7 * cellY) / 2;
  // One filter byte, then RGBA.
  const raw = Buffer.alloc((size * 4 + 1) * size, 255);
  for (let y = 0; y < size; y++) {
    const start = y * (size * 4 + 1);
    raw[start] = 0;
    for (let x = 0; x < size; x++) {
      const column = Math.floor((x - left) / cellX);
      const row = Math.floor((y - top) / cellY);
      const ink =
        Math.min(x, y, size - 1 - x, size - 1 - y) < border ||
        (column >= 0 &&
          rows[Math.floor(column / 6)]?.[row]?.[column % 6] === "1");
      if (ink) raw.fill(0, start + 1 + x * 4, start + 4 + x * 4);
    }
  }
  const chunk = (type: string, data: Uint8Array) => {
    const body = Buffer.concat([Buffer.from(type, "latin1"), data]);
    const out = Buffer.alloc(body.length + 8);
    out.writeUInt32BE(data.length, 0);
    body.copy(out, 4);
    out.writeUInt32BE(crc32(body) >>> 0, body.length + 4);
    return out;
  };
  const header = Buffer.alloc(13);
  header.writeUInt32BE(size, 0);
  header.writeUInt32BE(size, 4);
  header.set([8, 6, 0, 0, 0], 8);
  return Buffer.concat([
    Buffer.from("89504e470d0a1a0a", "hex"),
    chunk("IHDR", header),
    chunk("IDAT", deflateSync(raw)),
    chunk("IEND", Buffer.alloc(0)),
  ]);
}

// Host files for the emulator's virtual scene, in the order of frames.
export function numberPosters(): [Buffer, Buffer] {
  return [poster(frames[0].number), poster(frames[1].number)];
}

// Resources Toren1BD.posters: the 2 m wall poster is centered at
// (-0.807, 0.320, 5.316) and turned -150 degrees about the vertical axis. This
// is 1.4 m along its normal, clear of the furniture, with the same turn.
const position = [-1.507, 0.32, 4.104];
const rotation = [0, -150, 0];

// Same format as resources/macros: length-prefixed protobuf records, a header
// and then physical model events. The header is the bundled Reset_position macro.
function aimMacro() {
  const record = (data: Buffer) => {
    const length = Buffer.alloc(4);
    length.writeUInt32BE(data.length);
    return Buffer.concat([length, data]);
  };
  const event = (parameter: number, values: number[]) => {
    const floats = Buffer.alloc(12);
    values.forEach((value, i) => floats.writeFloatLE(value, i * 4));
    // delay 0; physical_model { type; target_value { data } }
    return record(
      Buffer.concat([
        Buffer.from([8, 0, 0x92, 3, 18, 8, parameter, 0x1a, 14, 10, 12]),
        floats,
      ]),
    );
  };
  return Buffer.concat([
    record(
      Buffer.from("080212141212080612060a0400507d441a060a0400507d44", "hex"),
    ),
    event(0, position),
    event(1, rotation),
  ]);
}

const files = (home: string) => {
  const dir = join(home, "camera");
  return {
    dir,
    first: join(dir, "first.png"),
    second: join(dir, "second.png"),
    aim: join(dir, "aim.macro"),
  };
};

/**
 * Writes the scene under the private emulator home and returns the launch
 * arguments that replace ["-camera-back", "none"]. Call once per fresh home.
 */
export function cameraArgs(home: string, posters = numberPosters()): string[] {
  // The console splits on whitespace, so such a path could not be sent later.
  if (!isAbsolute(home) || /\s/.test(home))
    throw Error("Camera scene needs an absolute home without whitespace");
  const scene = files(home);
  mkdirSync(scene.dir, { recursive: true, mode: 0o700 });
  const write = (path: string, data: Buffer) =>
    writeFileSync(path, data, { mode: 0o600, flag: "wx" });
  write(scene.first, posters[0]);
  write(scene.second, posters[1]);
  write(scene.aim, aimMacro());
  return [
    "-camera-back",
    "virtualscene",
    "-virtualscene-poster",
    "wall=" + scene.first,
  ];
}

async function emu(command: Command, args: string[]) {
  const reply = await command(["emu", ...args], 15000);
  if (/^KO/m.test(reply)) throw Error("Camera scene console command rejected");
  return reply;
}

async function locate(command: Command) {
  const reply = await emu(command, ["avd", "path"]);
  const home = reply.match(/^(\/\S+)\/avd\/phone\.avd\r?$/m)?.[1];
  if (!home) throw Error("Camera scene home not found");
  const scene = files(home);
  // The console accepts a missing image path, so check before sending it.
  for (const path of [scene.second, scene.aim])
    if (!statSync(path, { throwIfNoEntry: false })?.isFile())
      throw Error("Camera scene was not prepared");
  return scene;
}

/** Points the camera at the poster. Call after boot, before the first capture. */
export async function aimCamera(command: Command): Promise<void> {
  const scene = await locate(command);
  await emu(command, ["automation", "play", scene.aim]);
  // Playback returns at once and the pose is interpolated.
  await Bun.sleep(1500);
}

/** Replaces the first poster with the second. A new capture then shows it. */
export async function changeFrame(command: Command): Promise<void> {
  const scene = await locate(command);
  await emu(command, ["virtualscene-image", "wall", scene.second]);
  // The renderer loads the texture on a worker thread.
  await Bun.sleep(1500);
}
