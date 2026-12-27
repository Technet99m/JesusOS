// Linux host side. Only the processes started here are signalled.
import {
  existsSync,
  mkdirSync,
  readFileSync,
  readdirSync,
  readlinkSync,
  realpathSync,
  statSync,
  symlinkSync,
  unlinkSync,
  writeFileSync,
} from "node:fs";
import { join, relative } from "node:path";

export const product = "lineage_sdk_phone_x86_64";
export type Image = ReturnType<typeof imageInfo>;

export function imageInfo(kind: string, source: string) {
  const dir = realpathSync(source);
  if (kind === "stock") {
    const match = dir.match(
      /\/system-images\/(android-[\d.]+)\/([\w-]+)\/x86_64$/,
    );
    if (!match || !existsSync(join(dir, "system.img")))
      throw Error("Expected SDK system-images/android-<API>/<tag>/x86_64");
    return { kind, dir, target: match[1], tag: match[2], fingerprint: "" };
  }
  if (kind !== "lineage") throw Error("Use --kind lineage or --kind stock");
  const fingerprint = readFileSync(
    join(dir, `build_fingerprint-${product}.txt`),
    "utf8",
  ).trim();
  if (
    !fingerprint.includes(`/${product}/`) ||
    !fingerprint.includes(":userdebug/")
  )
    throw Error("Expected a LineageOS phone userdebug fingerprint");
  return { kind, dir, target: "android-37", tag: "lineage", fingerprint };
}

// Mirror goldfish's emu_img_zip file layout without copying a multi-GiB zip.
// The disposable AVD owns all writable disks, keys and snapshots.
export function phone(home: string, image: Image, adb: string, port: number) {
  const avd = join(home, "avd");
  const data = join(avd, "phone.avd");
  const sdk = join(home, "sdk");
  const path = `system-images/${image.target}/${image.tag}/x86_64`;
  const dir = join(sdk, path);
  mkdirSync(data, { recursive: true });
  mkdirSync(join(sdk, "platform-tools"), { recursive: true });
  symlinkSync(adb, join(sdk, "platform-tools/adb"));
  if (image.kind === "stock") {
    mkdirSync(join(dir, ".."), { recursive: true });
    symlinkSync(image.dir, dir);
  } else {
    mkdirSync(dir, { recursive: true });
    for (const file of [
      "system-qemu.img",
      "ramdisk-qemu.img",
      "vendor-qemu.img",
      "kernel-ranchu",
      "system/build.prop",
      "advancedFeatures.ini",
      "encryptionkey.img",
      "kernel_cmdline.txt",
      "VerifiedBootParams.textproto",
      "data",
    ]) {
      const src = realpathSync(join(image.dir, file));
      symlinkSync(
        src,
        join(dir, file.replace("-qemu.img", ".img").replace("system/", "")),
      );
    }
  }
  writeFileSync(
    join(avd, "phone.ini"),
    `path=${data}\ntarget=${image.target}\n`,
  );
  writeFileSync(
    join(data, "config.ini"),
    `AvdId=phone
avd.ini.displayname=JesusOS ${image.kind} smoke
abi.type=x86_64
hw.cpu.arch=x86_64
hw.keyboard=yes
hw.lcd.width=720
hw.lcd.height=1280
hw.lcd.density=320
hw.sdCard=no
disk.dataPartition.size=6G
image.sysdir.1=${relative(sdk, dir)}/
tag.id=${image.tag}
`,
  );
  return {
    PATH: process.env.PATH,
    LD_LIBRARY_PATH: process.env.LD_LIBRARY_PATH,
    HOME: home,
    TMPDIR: home,
    XDG_RUNTIME_DIR: home,
    ANDROID_HOME: sdk,
    ANDROID_SDK_ROOT: sdk,
    ANDROID_AVD_HOME: avd,
    ANDROID_ADB_SERVER_PORT: String(port),
    ADB_USB: "0",
    ADB_MDNS: "0",
    ADB_EMU: "0",
    ADB_LOCAL_TRANSPORT_MAX_PORT: "0",
  };
}

// An emulator serial is derived from a port. Check the actual listener inode,
// so even a race to bind that port cannot redirect adb to another emulator.
function listeners() {
  const sockets = [];
  for (const file of ["/proc/net/tcp", "/proc/net/tcp6"]) {
    if (file.endsWith("6") && !existsSync(file)) continue;
    for (const line of readFileSync(file, "utf8").trim().split("\n").slice(1)) {
      const fields = line.trim().split(/\s+/);
      if (fields[3] !== "0A") continue;
      const [address, port] = fields[1].split(":");
      sockets.push({
        address,
        port: parseInt(port, 16),
        inode: `socket:[${fields[9]}]`,
      });
    }
  }
  return sockets;
}

export function requireFree(ports: number[]) {
  for (const socket of listeners())
    if (ports.includes(socket.port))
      throw Error(`Port ${socket.port} already in use`);
}

export function owns(pid: number, ports: number[]) {
  const sockets = listeners();
  const descriptors = new Set<string>();
  const path = `/proc/${pid}/fd`;
  for (const fd of readdirSync(path)) {
    try {
      descriptors.add(readlinkSync(join(path, fd)));
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code !== "ENOENT") throw error;
    }
  }
  const found = new Set<number>();
  for (const { port, address, inode } of sockets) {
    if (!descriptors.has(inode)) {
      if (ports.includes(port)) throw Error(`Unowned listener on ${port}`);
      continue;
    }
    if (
      ![
        "0100007F",
        "00000000000000000000000001000000",
        "0000000000000000FFFF00000100007F",
      ].includes(address)
    )
      throw Error(`Non-loopback listener on ${port}`);
    found.add(port);
  }
  return ports.every((port) => found.has(port));
}

const limit = 128 * 1024;
export async function tail(stream: ReadableStream<Uint8Array>, max = limit) {
  const chunks: Uint8Array[] = [];
  let size = 0,
    truncated = false;
  for await (const chunk of stream) {
    if (!chunk.byteLength) continue;
    size += chunk.byteLength;
    chunks.push(chunk);
    if (size > max) truncated = true;
    while (size - chunks[0].byteLength >= max)
      size -= chunks.shift()!.byteLength;
  }
  return { bytes: Buffer.concat(chunks).subarray(-max), truncated };
}

export function log(path: string, text: string) {
  const filtered = text.replace(
    /^.*(?:token|secret|password|authorization|cookie|bearer|private.?key|preshared.?key|adb.?pub(?:lic.?)?key).*$/gim,
    "[omitted]",
  );
  writeFileSync(path, Buffer.from(filtered).subarray(-limit));
}

// These files are generated in a new per-boot home. Never use the caller's keys.
export function removeAuth(home: string) {
  for (const name of [
    ".android/adbkey",
    ".android/adbkey.pub",
    ".emulator_console_auth_token",
  ]) {
    try {
      unlinkSync(join(home, name));
    } catch (error) {
      if ((error as NodeJS.ErrnoException).code !== "ENOENT") throw error;
    }
  }
}

// Only a failed bridge subprocess can indicate a transient disconnect.
// Ownership failures and cancellation must propagate immediately.
export class AdbFailure extends Error {}

export type Env = ReturnType<typeof phone>;
let cancelled = false;
const children = new Set<Bun.Subprocess>();
for (const signal of ["SIGTERM", "SIGINT"] as const) {
  process.on(signal, () => {
    cancelled = true;
    for (const proc of children) proc.kill("SIGTERM");
  });
}

export function checkCancelled() {
  if (cancelled) throw Error("Cancelled");
}

export function track<T extends Bun.Subprocess>(child: T) {
  children.add(child);
  child.exited.finally(() => children.delete(child));
  return child;
}

export function spawn(env: Env, cmd: string[], input?: Uint8Array) {
  checkCancelled();
  const child = Bun.spawn(cmd, {
    cwd: env.HOME,
    env,
    stdin: input ?? "ignore",
    stdout: "pipe",
    stderr: "pipe",
  });
  return track(child);
}

export function service(env: Env, cmd: string[], file: string) {
  const proc = spawn(env, cmd);
  const stdout = tail(proc.stdout);
  const stderr = tail(proc.stderr);
  return {
    running: () => proc.exitCode === null && !proc.signalCode && !cancelled,
    owns(ports: number[]) {
      if (proc.exitCode !== null || proc.signalCode || cancelled)
        throw Error(`${cmd[0]} exited (${proc.signalCode ?? proc.exitCode})`);
      return owns(proc.pid, ports);
    },
    async stop() {
      if (proc.exitCode === null && !proc.signalCode) proc.kill("SIGTERM");
      const timer = setTimeout(() => proc.kill("SIGKILL"), 5000);
      try {
        await proc.exited;
        log(file, `${(await stdout).bytes}\n${(await stderr).bytes}`);
      } finally {
        clearTimeout(timer);
      }
    },
  };
}

// Prepare one private identity before either process can create its own key.
export async function startBridge(
  env: Env,
  adb: string,
  serial: string,
  port: number,
) {
  const key = join(env.HOME, ".android/adbkey");
  mkdirSync(join(env.HOME, ".android"), { mode: 0o700 });
  try {
    const child = spawn(env, [adb, "keygen", key]);
    const timer = setTimeout(() => child.kill("SIGKILL"), 10000);
    try {
      const [code] = await Promise.all([
        child.exited,
        tail(child.stdout),
        tail(child.stderr),
      ]);
      if (code !== 0 || !statSync(key).size || !statSync(key + ".pub").size)
        throw Error("Private ADB key generation failed");
    } finally {
      clearTimeout(timer);
    }
    return service(
      env,
      [adb, "-L", `tcp:${port}`, "--one-device", serial, "server", "nodaemon"],
      join(env.HOME, "adb.log"),
    );
  } catch (error) {
    removeAuth(env.HOME);
    throw error;
  }
}
