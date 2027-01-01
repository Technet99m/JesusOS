// Cross-layer check of background media volume and brightness. The real phone-mcp talks to
// the real Android endpoint over its abstract socket, in a private namespace. Only the
// Android framework is simulated, so this needs no device and changes no host setting.
import { afterAll, beforeAll, beforeEach, expect, test } from "bun:test";
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const json = process.env.ANDROID_JSON_JAR;
const check = test.skipIf(!json);
const root = join(import.meta.dir, "../..");
const fakes = join(import.meta.dir, "system-controls");
const initial = {
  trusted_runtime: 1,
  owner_foreground: 1,
  audio_control: 1,
  write_settings: 1,
  screen_brightness: 100,
  screen_brightness_mode: 0,
  volume: 5,
  volume_min: 0,
  volume_max: 25,
  volume_fixed: 0,
};
type Name = keyof typeof initial;
let dir: string;
let android: Bun.Subprocess<"ignore", "pipe", "inherit">;
let log = "";

// The test's own view of Android, independent of the endpoint and the MCP server.
function state() {
  const lines = readFileSync(join(dir, "state"), "utf8").trim().split("\n");
  return Object.fromEntries(
    lines.map((line) => [line.split("=")[0], Number(line.split("=")[1])]),
  ) as Record<Name, number>;
}
function setState(change: Partial<Record<Name, number>> = {}) {
  const lines = Object.entries({ ...initial, ...change });
  writeFileSync(
    join(dir, "state"),
    lines.map(([name, value]) => `${name}=${value}\n`).join(""),
  );
}
function build(args: string[], cwd = root, env = {}) {
  const result = Bun.spawnSync(args, { cwd, env: { ...process.env, ...env } });
  expect(result.exitCode, result.stderr.toString()).toBe(0);
}

beforeAll(async () => {
  if (!json) return;
  dir = mkdtempSync(join(tmpdir(), "system-controls-"));
  setState();
  const source = join(root, "apps/PhoneAgent/src/org/jesusos/phoneagent");
  // The list is closed: no AgentService, Decisions, consent or accessibility class.
  const real = [
    "PhoneAgentApp",
    "SystemEndpoint",
    "SystemControls",
    "Brightness",
    "MediaVolume",
    "JsonLine",
  ].map((name) => join(source, name + ".java"));
  const fake = [...new Bun.Glob("**/*.java").scanSync(fakes)].map((file) =>
    join(fakes, file),
  );
  build(
    ["javac", "--release", "17", "-Xlint:all", "-Werror", "-cp", json].concat(
      ["-d", dir],
      real,
      fake,
    ),
  );
  build(
    ["go", "build", "-buildvcs=false", "-o", join(dir, "phone-mcp"), "."],
    join(root, "tools/phone-agent"),
    { CGO_ENABLED: "0", GOPROXY: "off", GOTOOLCHAIN: "local" },
  );
  android = Bun.spawn(
    [
      "java",
      "-Dstate=" + join(dir, "state"),
      "-Dsockets=" + dir,
      "-cp",
      dir + ":" + json,
      "org.jesusos.phoneagent.Process",
    ],
    { stdin: "ignore", stdout: "pipe", stderr: "inherit" },
  );
  void (async () => {
    for await (const chunk of android.stdout)
      log += new TextDecoder().decode(chunk);
  })();
  for (let n = 0; n < 200 && !log.includes("listening"); n++)
    await Bun.sleep(50);
  expect(log).toContain("listening");
}, 60000);

beforeEach(() => {
  if (!json) return;
  setState();
  log = "";
});

afterAll(async () => {
  if (!dir) return;
  android?.kill();
  await android?.exited;
  rmSync(dir, { recursive: true });
});

type Call = ["system_get" | "system_set", Record<string, unknown>];
async function chat(calls: Call[], pin = "10000") {
  const guest = Bun.spawn(
    ["unshare", "--user", "--net", "--map-user=10000", "--map-group=10000"]
      .concat(process.execPath, join(fakes, "guest.ts"))
      .concat(dir, pin),
    { stdin: "pipe", stdout: "pipe", stderr: "inherit" },
  );
  const send = (id: number, method: string, params: object) =>
    guest.stdin.write(
      JSON.stringify({ jsonrpc: "2.0", id, method, params }) + "\n",
    );
  send(0, "initialize", { protocolVersion: "2025-11-25", capabilities: {} });
  calls.forEach(([name, args], i) =>
    send(i + 1, "tools/call", { name, arguments: args }),
  );
  guest.stdin.end();
  const replies = (await new Response(guest.stdout).text())
    .trim()
    .split("\n")
    .map((line) => JSON.parse(line));
  expect(await guest.exited).toBe(0);
  return calls.map((_, i) => {
    const { result } = replies.find((reply) => reply.id === i + 1);
    const text: string = result.content[0].text;
    return result.isError ? { failed: text } : JSON.parse(text);
  });
}

check(
  "reads and changes both settings and reports what Android holds",
  async () => {
    const results = await chat([
      ["system_get", { setting: "media_volume" }],
      ["system_set", { setting: "media_volume", value: 12 }],
      ["system_get", { setting: "media_volume" }],
      ["system_get", { setting: "brightness" }],
      ["system_set", { setting: "brightness", value: 180 }],
      ["system_get", { setting: "brightness" }],
    ]);
    const volume = { setting: "media_volume", min: 0, max: 25, mode: "normal" };
    const light = { setting: "brightness", min: 1, max: 255, mode: "manual" };
    expect(results).toEqual([
      { ...volume, value: 5 },
      { ...volume, requested: 12, value: 12 },
      { ...volume, value: 12 },
      { ...light, value: 100 },
      { ...light, requested: 180, value: 180 },
      { ...light, value: 180 },
    ]);
    expect(state()).toEqual({ ...initial, volume: 12, screen_brightness: 180 });
  },
);

check("says when Android's range limits a value", async () => {
  const [loud, dark] = await chat([
    ["system_set", { setting: "media_volume", value: 90 }],
    ["system_set", { setting: "brightness", value: -4 }],
  ]);
  expect(loud).toMatchObject({ requested: 90, value: 25, clamped: true });
  expect(dark).toMatchObject({ requested: -4, value: 1, clamped: true });
  expect(state()).toMatchObject({ volume: 25, screen_brightness: 1 });
});

check("keeps adaptive brightness on and reports it", async () => {
  setState({ screen_brightness_mode: 1 });
  const [result] = await chat([
    ["system_set", { setting: "brightness", value: 60 }],
  ]);
  expect(result).toMatchObject({ value: 60, mode: "adaptive" });
  expect(state()).toMatchObject({
    screen_brightness: 60,
    screen_brightness_mode: 1,
  });
});

check(
  "a volume change that Android silently ignores is a failure",
  async () => {
    setState({ audio_control: 0 });
    const [result] = await chat([
      ["system_set", { setting: "media_volume", value: 12 }],
    ]);
    expect(result.failed).toContain("did not take effect");
    expect(state().volume).toBe(5);
  },
);

check("refusals change nothing and name the reason", async () => {
  const light: Call = ["system_set", { setting: "brightness", value: 60 }];
  const sound: Call = ["system_set", { setting: "media_volume", value: 12 }];
  for (const [change, call, reason] of [
    [{ write_settings: 0 }, light, "Modify system settings"],
    [{ owner_foreground: 0 }, sound, "unlock"],
    [{ volume_fixed: 1 }, sound, "no adjustable level"],
  ] as const) {
    setState(change);
    const [result] = await chat([[...call]]);
    expect(result.failed).toContain(reason);
    expect(result.failed).toContain("Nothing was changed");
    expect(state()).toEqual({ ...initial, ...change });
  }
});

check("neither side serves an unexpected peer", async () => {
  const call: Call = ["system_set", { setting: "media_volume", value: 12 }];
  // phone-mcp expects another controller, so Android must not see a request at all.
  const [wrongController] = await chat([call], "10001");
  expect(wrongController.failed).toContain("Nothing was changed");
  expect(state()).toEqual(initial);
  // Android does not trust the caller. It closes without a reply.
  setState({ trusted_runtime: 0 });
  const [wrongCaller] = await chat([call]);
  expect(wrongCaller.failed).toContain("outcome is unknown");
  expect(state()).toEqual({ ...initial, trusted_runtime: 0 });
});

check("accepts no other setting, field or raw command", async () => {
  const results = await chat([
    ["system_get", { setting: "screen_brightness_mode" }],
    ["system_set", { setting: "brightness", value: 60, mode: "manual" }],
    ["system_set", { setting: "media_volume", value: "12; reboot" }],
  ]);
  for (const result of results)
    expect(result.failed).toContain("Nothing was sent");
  expect(log).toBe("");
  expect(state()).toEqual(initial);
});
