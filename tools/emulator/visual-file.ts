// Short-lived private PNG for showing one approved synthetic Jelly capture in T3.
// Only the five-bar test pattern is accepted, so no other screen content can be
// written. Errors raised here carry fixed text only: paths may be private.

import {
  closeSync,
  fchmodSync,
  fstatSync,
  lstatSync,
  mkdtempSync,
  openSync,
  readdirSync,
  realpathSync,
  rmdirSync,
  unlinkSync,
  writeFileSync,
  type Stats,
} from "node:fs";
import { isAbsolute, join } from "node:path";
import { crc32, deflateSync } from "node:zlib";

const width = 150;
const height = 60;
const barWidth = 30;
const stride = width * 3;
const palette = [0xff0000, 0x0000ff, 0x00ff00, 0xffff00, 0xff00ff];

function check(ok: unknown, what: string): asserts ok {
  if (!ok) throw Error("Visual file check failed: " + what);
}

// Runs one step and replaces any error it raises with fixed text.
function attempt<T>(what: string, step: () => T): T {
  try {
    return step();
  } catch {
    throw Error("Visual file check failed: " + what);
  }
}

function checkPixels(rgb: Uint8Array) {
  check(rgb.length === stride * height, "image size");
  const pixel = (x: number, y: number) => {
    const at = y * stride + x * 3;
    return (rgb[at]! << 16) | (rgb[at + 1]! << 8) | rgb[at + 2]!;
  };
  const bars = palette.map((_, bar) => pixel(bar * barWidth, 0));
  check(
    palette.every((color) => bars.includes(color)),
    "bar colors",
  );
  for (let y = 0; y < height; y++)
    for (let x = 0; x < width; x++)
      check(pixel(x, y) === bars[Math.floor(x / barWidth)], "flat bars");
}

function chunk(type: string, data: Uint8Array) {
  const body = Buffer.concat([Buffer.from(type, "latin1"), data]);
  const out = Buffer.alloc(body.length + 8);
  out.writeUInt32BE(data.length, 0);
  body.copy(out, 4);
  out.writeUInt32BE(crc32(body), body.length + 4);
  return out;
}

function encodePng(rgb: Uint8Array) {
  const header = Buffer.alloc(13);
  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(height, 4);
  header.set([8, 2, 0, 0, 0], 8); // 8-bit RGB, not interlaced
  const rows = Buffer.alloc((stride + 1) * height); // filter byte 0 per row
  for (let y = 0; y < height; y++)
    rows.set(rgb.subarray(y * stride, (y + 1) * stride), y * (stride + 1) + 1);
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk("IHDR", header),
    chunk("IDAT", deflateSync(rows)),
    chunk("IEND", Buffer.alloc(0)),
  ]);
}

function isPrivateDir(stat: Stats) {
  return (
    stat.isDirectory() &&
    stat.uid === process.getuid!() &&
    (stat.mode & 0o7777) === 0o700
  );
}

function checkWorkspace(workspace: string) {
  const ok = attempt(
    "workspace",
    () =>
      isAbsolute(workspace) &&
      realpathSync(workspace) === workspace &&
      isPrivateDir(lstatSync(workspace)) &&
      readdirSync(workspace).length === 0,
  );
  check(ok, "workspace");
}

function same(a: Stats, b: Stats) {
  return a.dev === b.dev && a.ino === b.ino;
}

// Removes only the file and directory created here. Anything else stays and
// fails the cleanup.
function cleanUp(dir: string, dirStat: Stats, file: string, fileStat?: Stats) {
  attempt("cleanup", () => {
    const nowDir = lstatSync(dir);
    check(nowDir.isDirectory() && same(nowDir, dirStat), "directory changed");
    const nowFile = lstatSync(file, { throwIfNoEntry: false });
    if (nowFile) {
      check(fileStat && same(nowFile, fileStat), "file changed");
      unlinkSync(file);
    }
    rmdirSync(dir);
  });
}

/**
 * Writes the approved five-bar capture to a private PNG, passes its path to
 * `use`, then removes it. The workspace must be empty, so calls cannot overlap.
 * An error from `use` is rethrown unchanged; if cleanup also fails, the cleanup
 * error is thrown with the first error as its cause.
 */
export async function withVisualFile<T>(
  workspace: string,
  rgb: Uint8Array,
  use: (path: string) => Promise<T>,
): Promise<T> {
  check(rgb instanceof Uint8Array, "image type");
  check(rgb.length === stride * height, "image size");
  const pixels = Uint8Array.from(rgb); // checked and encoded from one copy
  checkPixels(pixels);
  const png = encodePng(pixels);
  checkWorkspace(workspace);

  const dir = attempt("create directory", () =>
    mkdtempSync(join(workspace, "visual-")),
  );
  const file = join(dir, "image.png");
  const dirStat = attempt("create directory", () => lstatSync(dir));
  let fileStat: Stats | undefined;
  let failure: { error: unknown } | undefined;
  try {
    attempt("create file", () => {
      check(isPrivateDir(dirStat), "directory mode");
      const fd = openSync(file, "wx", 0o600);
      try {
        fileStat = fstatSync(fd);
        fchmodSync(fd, 0o600);
        writeFileSync(fd, png);
      } finally {
        closeSync(fd);
      }
    });
    return await use(file);
  } catch (error) {
    failure = { error };
    throw error;
  } finally {
    try {
      cleanUp(dir, dirStat, file, fileStat);
    } catch (error) {
      if (failure) (error as Error).cause = failure.error;
      throw error;
    }
  }
}
