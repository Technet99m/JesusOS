import { createReadStream, existsSync, realpathSync, statSync } from "node:fs";
import { join, resolve } from "node:path";
import { createHash } from "node:crypto";
import { isIPv4 } from "node:net";

export function hostAddress(host: string) {
  if (
    !isIPv4(host) ||
    !/^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.)/.test(host)
  )
    throw Error("Expected a private IPv4 address");
  return host;
}

export function parseMetadata(text: string) {
  const fields = new Map<string, string>();
  for (const line of text.trim().split("\n")) {
    const i = line.indexOf("=");
    const key = line.slice(0, i);
    if (i < 1 || fields.has(key)) throw Error("Invalid OTA metadata");
    fields.set(key, line.slice(i + 1).trim());
  }
  const get = (key: string) => fields.get(key) ?? "";
  const target = get("post-build-incremental");
  const source = get("pre-build-incremental");
  const patch = get("post-security-patch-level");
  if (
    get("ota-type") !== "AB" ||
    get("pre-device") !== "OnePlus8Pro" ||
    get("post-sdk-level") !== "37" ||
    !get("post-build") ||
    !/^\d{10}$/.test(target) ||
    get("post-timestamp") !== target ||
    !/^\d{4}-\d\d-\d\d$/.test(patch) ||
    ["ota-wipe", "ota-downgrade", "spl-downgrade"].some((k) => fields.has(k)) ||
    fields.has("pre-build") !== fields.has("pre-build-incremental") ||
    (fields.has("pre-build-incremental") &&
      (!/^\d{10}$/.test(source) || source >= target))
  )
    throw Error(
      "Expected a forward, non-wiping OnePlus 8 Pro Android 17 A/B OTA",
    );
  return { target, source, patch, fingerprint: get("post-build") };
}

type Release = ReturnType<typeof parseMetadata> & {
  path: string;
  sha256: string;
  size: number;
};

async function load(filename: string, certificate: string): Promise<Release> {
  // Resolve channel links once, so a switch cannot redirect a verified download.
  const file = realpathSync(filename);
  // Always use the known release certificate, never a certificate from the ZIP.
  const verified = Bun.spawnSync([
    "check_ota_package_signature",
    certificate,
    file,
  ]);
  if (verified.exitCode !== 0) {
    // Host tool output can include private file paths.
    if (!Bun.which("delta_generator"))
      throw Error("OTA verification requires delta_generator in PATH");
    if (verified.stderr.toString().includes("No space left on device"))
      throw Error("Insufficient temporary space for OTA verification");
    throw Error("OTA signature verification failed");
  }
  const metadata = Bun.spawnSync([
    "unzip",
    "-p",
    file,
    "META-INF/com/android/metadata",
  ]);
  if (metadata.exitCode !== 0) throw Error("Missing metadata");
  const hash = createHash("sha256");
  for await (const chunk of createReadStream(file)) hash.update(chunk);
  return {
    ...parseMetadata(metadata.stdout.toString()),
    path: file,
    size: statSync(file).size,
    sha256: hash.digest("hex"),
  };
}

type Channel = { full: Release; delta?: Release };
export function handler(host: string, channels: Map<string, Channel>) {
  const origin = "https://" + hostAddress(host) + ":8443";
  const files = new Map<string, Release>();
  const filename = (file: Release) =>
    "JesusOS-L-" +
    file.target +
    (file.source ? "-from-" + file.source : "") +
    ".zip";
  const route = (file: Release) => "/ota/" + file.sha256 + "/" + filename(file);
  for (const { full, delta } of channels.values()) {
    if (
      full.source ||
      (delta &&
        (!delta.source ||
          full.target !== delta.target ||
          full.fingerprint !== delta.fingerprint ||
          full.patch !== delta.patch))
    )
      throw Error("Mismatched full and incremental packages");
    files.set(route(full), full);
    if (delta) files.set(route(delta), delta);
  }
  return (request: Request) => {
    if (!["GET", "HEAD"].includes(request.method))
      return new Response(null, { status: 405 });
    const path = new URL(request.url).pathname;
    const match = path.match(
      /^\/(stable|experimental)\/instantnoodlep\/unofficial\/(\d{10})$/,
    );
    if (match) {
      const channel = channels.get(match[1]);
      const current = match[2];
      const release =
        channel?.delta?.source === current ? channel.delta : channel?.full;
      // Omit streaming ranges: Android's update_engine does not share Updater's private CA.
      const updates =
        release && current < release.target
          ? [
              {
                datetime: Number(release.target),
                type: "unofficial",
                version: "24.0",
                files: [
                  {
                    filename: filename(release),
                    url: origin + route(release),
                    sha256: release.sha256,
                    size: release.size,
                    os_sdk_level: 37,
                    os_patch_level: release.patch,
                  },
                ],
              },
            ]
          : [];
      return Response.json(updates, {
        headers: { "Cache-Control": "no-store" },
      });
    }
    const file = files.get(path);
    if (!file) return new Response(null, { status: 404 });
    const range = request.headers.get("Range");
    let start = 0,
      end = file.size - 1;
    const headers = new Headers({
      "Accept-Ranges": "bytes",
      "Content-Type": "application/zip",
      ETag: '"' + file.sha256 + '"',
    });
    if (range !== null) {
      const parts = /^bytes=(\d+)-(\d*)$/.exec(range);
      if (parts) {
        start = Number(parts[1]);
        if (parts[2]) end = Math.min(end, Number(parts[2]));
      }
      if (!parts || start > end)
        return new Response(null, {
          status: 416,
          headers: { "Content-Range": "bytes */" + file.size },
        });
      headers.set(
        "Content-Range",
        "bytes " + start + "-" + end + "/" + file.size,
      );
    }
    headers.set("Content-Length", String(end - start + 1));
    return new Response(
      request.method === "HEAD"
        ? null
        : Bun.file(file.path).slice(start, end + 1),
      { status: range === null ? 200 : 206, headers },
    );
  };
}

if (import.meta.main) {
  const dir = resolve(process.argv[2] ?? ".");
  const host = hostAddress((await Bun.file(join(dir, "host")).text()).trim());
  const channels = new Map<string, Channel>();
  for (const name of ["experimental", "stable"]) {
    const folder = join(dir, name);
    if (!existsSync(folder)) continue;
    const certificate = join(dir, "releasekey.x509.pem");
    const full = await load(join(folder, "full.zip"), certificate);
    const delta = join(folder, "delta.zip");
    channels.set(name, {
      full,
      delta: existsSync(delta) ? await load(delta, certificate) : undefined,
    });
  }
  Bun.serve({
    hostname: host,
    port: 8443,
    idleTimeout: 120,
    tls: {
      key: Bun.file(join(dir, "server.key")),
      cert: Bun.file(join(dir, "server.pem")),
    },
    fetch: handler(host, channels),
  });
  console.log(
    "Private Updater feed ready for",
    channels.size,
    "release channels",
  );
}
