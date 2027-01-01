import { afterAll, describe, expect, test } from "bun:test";
import { mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { handler, hostAddress, parseMetadata } from "./feed";

const base = [
  "ota-type=AB",
  "pre-device=OnePlus8Pro",
  "post-sdk-level=37",
  "post-build=target",
  "post-security-patch-level=2026-12-01",
  "post-build-incremental=1798668726",
  "post-timestamp=1798668726",
].join("\n");
const dir = mkdtempSync(join(tmpdir(), "ota-feed-"));
afterAll(() => rmSync(dir, { recursive: true }));
const fixture = join(dir, "body");
writeFileSync(fixture, "0123456789");
const full = {
  ...parseMetadata(base),
  size: 10,
  path: fixture,
  sha256: "a".repeat(64),
};
const delta = {
  ...full,
  ...parseMetadata(
    base + "\npre-build=source\npre-build-incremental=1798668725",
  ),
  sha256: "b".repeat(64),
};
const fetch = handler("10.0.0.1", new Map([["experimental", { full, delta }]]));
const feed = (build: string, channel = "experimental") =>
  fetch(
    new Request(
      "https://localhost/" + channel + "/instantnoodlep/unofficial/" + build,
    ),
  ).json();

describe("OnePlus OTA feed", () => {
  test("uses deltas only for the exact source and never offers old or cross-channel builds", async () => {
    expect((await feed("1798668725"))[0].files[0].sha256).toBe(delta.sha256);
    const file = (await feed("1798668724"))[0].files[0];
    expect(file.sha256).toBe(full.sha256);
    expect(file.url).toStartWith("https://10.0.0.1:8443/ota/");
    expect(file.ota_property_files).toBeUndefined();
    expect(await feed("1798668726")).toEqual([]);
    expect(await feed("1798668727")).toEqual([]);
    expect(await feed("1798668725", "stable")).toEqual([]);
  });
  test("serves only registered paths, supports resume and rejects malformed ranges", async () => {
    const url = (await feed("1798668725"))[0].files[0].url;
    const get = (range: string) =>
      fetch(new Request(url, { headers: { Range: range } }));
    const part = get("bytes=2-");
    expect(part.status).toBe(206);
    expect(part.headers.get("Content-Range")).toBe("bytes 2-9/10");
    expect(await part.text()).toBe("23456789");
    const bounded = get("bytes=2-5");
    expect(await bounded.text()).toBe("2345");
    const head = fetch(new Request(url, { method: "HEAD" }));
    expect(head.headers.get("Content-Length")).toBe("10");
    expect(await head.text()).toBe("");
    expect(get("bytes=10-").status).toBe(416);
    expect(get("bytes=3-2").status).toBe(416);
    expect(get("bytes=2-4,7-8").status).toBe(416);
    expect(fetch(new Request(url + "/../../server.key")).status).toBe(404);
    expect(fetch(new Request(url, { method: "POST" })).status).toBe(405);
  });
  test("rejects a mismatched delta and unsafe metadata", () => {
    expect(() =>
      handler(
        "10.0.0.1",
        new Map([
          ["stable", { full, delta: { ...delta, target: "1798668727" } }],
        ]),
      ),
    ).toThrow();
    for (const extra of [
      "ota-wipe=yes",
      "ota-downgrade=yes",
      "spl-downgrade=yes",
      "pre-build=unknown",
      "pre-device=OnePlus8Pro",
    ])
      expect(() => parseMetadata(base + "\n" + extra)).toThrow();
    for (const bad of ["AB", "OnePlus8Pro", "37", "2026-12-01", "1798668726"])
      expect(() => parseMetadata(base.replace(bad, "invalid"))).toThrow();
    for (const bad of [
      "0.0.0.0",
      "example.org",
      "192.0.2.10",
      "127.0.0.1",
      "172.32.0.1",
    ])
      expect(() => hostAddress(bad)).toThrow();
  });
});
