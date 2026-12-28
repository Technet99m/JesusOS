import { afterEach, beforeEach, expect, test } from "bun:test";
import {
  chmodSync,
  lstatSync,
  mkdirSync,
  mkdtempSync,
  readdirSync,
  readFileSync,
  realpathSync,
  renameSync,
  rmdirSync,
  symlinkSync,
  unlinkSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { basename, dirname, join } from "node:path";
import { crc32, inflateSync } from "node:zlib";
import { withVisualFile } from "./visual-file";

const red = [255, 0, 0];
const blue = [0, 0, 255];
const green = [0, 255, 0];
const yellow = [255, 255, 0];
const magenta = [255, 0, 255];
const standard = [red, blue, green, yellow, magenta];

function image(bars = standard) {
  const rgb = new Uint8Array(27_000);
  for (let i = 0; i < 9_000; i++)
    rgb.set(bars[Math.floor((i % 150) / 30)]!, i * 3);
  return rgb;
}

function permutations<T>(items: T[]): T[][] {
  if (items.length < 2) return [items];
  return items.flatMap((item, i) =>
    permutations(items.toSpliced(i, 1)).map((rest) => [item, ...rest]),
  );
}

// Independent strict decoder: exactly IHDR, IDAT and IEND, unfiltered rows.
function decode(png: Buffer) {
  expect(png.subarray(0, 8).toString("hex")).toBe("89504e470d0a1a0a");
  const chunks: { type: string; data: Buffer }[] = [];
  let at = 8;
  while (at < png.length) {
    const end = at + 8 + png.readUInt32BE(at);
    expect(png.readUInt32BE(end)).toBe(crc32(png.subarray(at + 4, end)));
    chunks.push({
      type: png.toString("latin1", at + 4, at + 8),
      data: png.subarray(at + 8, end),
    });
    at = end + 4;
  }
  expect(at).toBe(png.length);
  expect(chunks.map((c) => c.type)).toEqual(["IHDR", "IDAT", "IEND"]);
  expect(chunks[0]!.data.toString("hex")).toBe("000000960000003c0802000000");
  expect(chunks[2]!.data.length).toBe(0);
  const rows = inflateSync(chunks[1]!.data);
  expect(rows.length).toBe(451 * 60);
  const rgb = new Uint8Array(27_000);
  for (let y = 0; y < 60; y++) {
    expect(rows[y * 451]).toBe(0);
    rgb.set(rows.subarray(y * 451 + 1, (y + 1) * 451), y * 450);
  }
  return rgb;
}

let root: string;
let workspace: string;
beforeEach(() => {
  root = realpathSync(mkdtempSync(join(tmpdir(), "visual-file-")));
  workspace = join(root, "workspace");
  mkdirSync(workspace, { mode: 0o700 });
});
// Plain rmdir also proves that each test left nothing behind.
afterEach(() => {
  rmdirSync(workspace);
  rmdirSync(root);
});

async function failure(run: Promise<unknown>): Promise<Error> {
  try {
    await run;
  } catch (error) {
    return error as Error;
  }
  throw Error("expected a failure");
}

async function rejected(what: string, rgb: Uint8Array, at = workspace) {
  let used = false;
  const error = await failure(
    withVisualFile(at, rgb, async () => {
      used = true;
    }),
  );
  expect(error.message).toBe("Visual file check failed: " + what);
  expect(used).toBe(false);
}

test("provides a private, exact PNG and removes it afterwards", async () => {
  const rgb = image();
  const result = await withVisualFile(workspace, rgb, async (path) => {
    const dir = dirname(path);
    expect(dirname(dir)).toBe(workspace);
    expect(basename(path)).toBe("image.png");
    expect(readdirSync(dir)).toEqual(["image.png"]);
    expect(lstatSync(dir).mode & 0o7777).toBe(0o700);
    expect(lstatSync(path).isFile()).toBe(true);
    expect(lstatSync(path).mode & 0o7777).toBe(0o600);
    await Bun.sleep(1);
    expect(decode(readFileSync(path))).toEqual(rgb);
    return 42;
  });
  expect(result).toBe(42);
  expect(readdirSync(workspace)).toEqual([]);
});

test("accepts every bar order", async () => {
  const orders = permutations(standard);
  expect(orders.length).toBe(120);
  for (const bars of orders) {
    const rgb = image(bars);
    await withVisualFile(workspace, rgb, async (path) => {
      expect(Buffer.compare(decode(readFileSync(path)), rgb)).toBe(0);
    });
  }
});

test("uses a new directory for each request", async () => {
  const seen = new Set<string>();
  for (let i = 0; i < 3; i++)
    await withVisualFile(workspace, image(), async (path) => seen.add(path));
  expect(seen.size).toBe(3);
});

test("rejects any other pixels before creating anything", async () => {
  await rejected("image type", Array.from(image()) as unknown as Uint8Array);
  await rejected("image size", image().subarray(1));
  await rejected("image size", new Uint8Array(27_001));
  await rejected("image size", new Uint8Array(36_000));
  await rejected("bar colors", new Uint8Array(27_000));
  await rejected("bar colors", image([red, red, green, yellow, magenta]));
  await rejected(
    "bar colors",
    image([red, blue, green, yellow, [0, 255, 255]]),
  );
  // First and last pixels of the image and both sides of a bar edge.
  for (const pixel of [1, 29, 30 + 150, 8_999]) {
    const rgb = image();
    rgb[pixel * 3 + 1]! ^= 1;
    await rejected("flat bars", rgb);
  }
});

test("rejects an unsafe workspace before creating anything", async () => {
  await rejected("workspace", image(), "workspace");
  await rejected("workspace", image(), workspace + "/");
  await rejected("workspace", image(), join(root, "missing"));

  const link = join(root, "link");
  symlinkSync(workspace, link);
  await rejected("workspace", image(), link);
  unlinkSync(link);

  for (const mode of [0o750, 0o701, 0o500]) {
    chmodSync(workspace, mode);
    await rejected("workspace", image());
  }
  chmodSync(workspace, 0o700);

  const other = join(workspace, "other");
  writeFileSync(other, "");
  await rejected("workspace", image());
  await rejected("workspace", image(), other);
  expect(readdirSync(workspace)).toEqual(["other"]);
  unlinkSync(other);
});

test("rethrows the caller's error after cleanup", async () => {
  const original = Error("viewer failed");
  const later = withVisualFile(workspace, image(), async () => {
    await Bun.sleep(1);
    throw original;
  });
  expect(await failure(later)).toBe(original);
  expect(readdirSync(workspace)).toEqual([]);

  const sync = withVisualFile(workspace, image(), () => {
    throw original;
  });
  expect(await failure(sync)).toBe(original);
  expect(readdirSync(workspace)).toEqual([]);
});

test("accepts a file that the caller already removed", async () => {
  await withVisualFile(workspace, image(), async (path) => unlinkSync(path));
  expect(readdirSync(workspace)).toEqual([]);
});

test("keeps unexpected files and reports the failed cleanup", async () => {
  const original = Error("viewer failed");
  let extra = "";
  const error = await failure(
    withVisualFile(workspace, image(), async (path) => {
      extra = join(dirname(path), "extra");
      writeFileSync(extra, "kept");
      throw original;
    }),
  );
  expect(error.message).toBe("Visual file check failed: cleanup");
  expect(error.cause).toBe(original);
  expect(readdirSync(dirname(extra))).toEqual(["extra"]);
  expect(readFileSync(extra, "utf8")).toBe("kept");
  unlinkSync(extra);
  rmdirSync(dirname(extra));
});

test("does not remove a replaced file or follow a replaced directory", async () => {
  let file = "";
  const moved = join(root, "moved");
  const replacedFile = await failure(
    withVisualFile(workspace, image(), async (path) => {
      file = path;
      renameSync(path, moved);
      writeFileSync(path, "kept");
    }),
  );
  expect(replacedFile.message).toBe("Visual file check failed: cleanup");
  expect(readFileSync(file, "utf8")).toBe("kept");
  unlinkSync(moved);
  unlinkSync(file);
  rmdirSync(dirname(file));

  const replacedDir = await failure(
    withVisualFile(workspace, image(), async (path) => {
      file = path;
      renameSync(dirname(path), moved);
      symlinkSync(moved, dirname(path));
    }),
  );
  expect(replacedDir.message).toBe("Visual file check failed: cleanup");
  expect(readdirSync(moved)).toEqual(["image.png"]);
  unlinkSync(dirname(file));
  unlinkSync(join(moved, "image.png"));
  rmdirSync(moved);
});
