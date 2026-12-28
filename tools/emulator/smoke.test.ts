import { test, expect } from "bun:test";
import {
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  statSync,
  writeFileSync,
} from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";

const port = 5668;
async function invoke(mode: string, ...options: string[]) {
  const dir = mkdtempSync(join(tmpdir(), "jesusos-test-"));
  const out = join(dir, "results");
  const stock = mode === "stock" || options.includes("STOCK");
  options = options.filter((arg) => arg !== "STOCK");
  const image = join(dir, "system-images/android-37.0/default/x86_64");
  mkdirSync(image, { recursive: true });
  writeFileSync(join(image, "system.img"), "");
  mkdirSync(join(dir, "system"));
  for (const file of [
    "system-qemu.img",
    "vendor-qemu.img",
    "ramdisk-qemu.img",
    "kernel-ranchu",
    "system/build.prop",
    "advancedFeatures.ini",
    "encryptionkey.img",
    "kernel_cmdline.txt",
    "VerifiedBootParams.textproto",
    "data",
  ])
    writeFileSync(join(dir, file), "");
  writeFileSync(
    join(dir, "build_fingerprint-lineage_sdk_phone_x86_64.txt"),
    "test/lineage_sdk_phone_x86_64/emu64x:17/id/1:userdebug/test-keys\n",
  );
  for (const name of ["adb", "emulator"]) {
    const escape = (s: string) => "'" + s.replaceAll("'", "'\\''") + "'";
    writeFileSync(
      join(dir, name),
      `#!/bin/sh\nexec ${escape(process.execPath)} ${escape(join(import.meta.dir, "fake.ts"))} ${mode} ${name} "$@"\n`,
      { mode: 0o700 },
    );
  }
  const invalid = [
    "invalid-phone-agent",
    "invalid-ask-screen",
    "invalid-agent-mode",
    "invalid-this-phone",
    "invalid-restart-runtime",
    "invalid-debug",
    "invalid-interrupt",
    "invalid-jelly-selection",
    "invalid-live-t3",
    "invalid-photo-picker",
    "invalid-profile-users",
    "invalid-wg-users",
  ].includes(mode);
  if (invalid) {
    for (const file of [
      "DebugSettingsTests.apk",
      "JellySelectionTests.apk",
      "PanelTests.apk",
      "peers",
      "probe",
      "ProbeApp.apk",
      "ProfileTests.apk",
      "LinkedTests.apk",
    ])
      writeFileSync(join(dir, file), "");
    options = options.map((v) => (v === "DIR" ? dir : v));
  }
  const proc = Bun.spawn(
    [
      process.execPath,
      join(import.meta.dir, "smoke.ts"),
      "--out",
      out,
      "--port",
      String(port),
      "--kind",
      ...(stock ? ["stock", "--image", image] : ["lineage"]),
      "--timeout",
      "6",
      ...options,
    ],
    {
      env: {
        PATH: dir,
        ANDROID_PRODUCT_OUT: dir,
        ANDROID_SERIAL: "physical-test",
        TMPDIR: dir,
      },
      stderr: "pipe",
      stdout: "pipe",
      timeout: 75000,
    },
  );
  const [code, err, stdout] = await Promise.all([
    proc.exited,
    new Response(proc.stderr).text(),
    new Response(proc.stdout).text(),
  ]);
  if (invalid) {
    expect(code).not.toBe(0);
    expect(err).toContain(
      mode === "invalid-debug" ? "--debug-settings" : "--" + mode.slice(8),
    );
    expect(existsSync(out)).toBeFalse();
    return {
      code,
      err,
      stdout,
      run: "",
      read: (_path: string) => "",
      summary: null,
    };
  }
  expect(existsSync(out), err).toBeTrue();
  const run = join(out, readdirSync(out)[0]);
  const read = (path: string) => readFileSync(join(run, path), "utf8");
  return {
    code,
    err,
    stdout,
    read,
    run,
    summary: JSON.parse(read("summary.json")),
  };
}

test("two separate Lineage wipes, reboot each, retain bounded evidence", async () => {
  const r = await invoke("pass", "--provision", "--restore-snapshot");
  expect(r.code, r.err).toBe(0);
  expect(r.summary.passed).toBe(2);
  expect(r.summary.wgUsers).toBeFalse();
  expect(statSync(r.run).mode & 0o077).toBe(0);
  for (const cold of ["cold-1", "cold-2"]) {
    const commands = r.read(cold + "/commands.log");
    for (const path of [
      ".android/adbkey",
      ".android/adbkey.pub",
      ".emulator_console_auth_token",
    ])
      expect(existsSync(join(r.run, cold, path))).toBeFalse();
    const stop = "shell pm disable-user --user 0 org.lineageos.setupwizard";
    expect(commands.split(stop)).toHaveLength(2);
    expect(commands.indexOf(stop)).toBeLessThan(
      commands.indexOf("settings put global device_provisioned 1"),
    );
    expect(commands).toContain(
      "shell pm disable-user --user 0 org.lineageos.setupwizard",
    );
    expect(commands).toContain(
      "shell am start -W -a android.settings.SETTINGS",
    );
    expect(commands).toContain("android.intent.category.BROWSABLE");
    const networkPath = commands.match(/GET \/([0-9a-f-]{36}) HTTP/)?.[1];
    const pagePath = commands.match(
      /BROWSABLE -d http:\/\/10\.0\.2\.2:\d+\/([0-9a-f-]{36})/,
    )?.[1];
    expect(networkPath).toBeDefined();
    expect(pagePath).toBeDefined();
    expect(networkPath).not.toBe(pagePath);
    expect(commands).toContain("reboot\n");
    expect(commands.includes("snapshot save clean")).toBe(cold === "cold-2");
    expect(commands.includes("snapshot load clean")).toBe(cold === "cold-2");
    if (cold === "cold-2") {
      expect(commands.indexOf("snapshot load clean")).toBeLessThan(
        commands.indexOf("android.settings.SETTINGS"),
      );
      expect(r.read(cold + "/events.json")).toContain("snapshot disk verified");
    }
    expect(r.read(cold + "/events.json").includes("snapshot restored")).toBe(
      cold === "cold-2",
    );
    expect(existsSync(join(r.run, cold, "after-reboot.png"))).toBeTrue();
  }
}, 85000);
test("stock SDK is clearly separated", async () => {
  const r = await invoke("stock", "--boots", "1");
  expect(r.code, r.err).toBe(0);
  expect(r.summary.image.kind).toBe("stock");
  expect(r.read("cold-1/events.json")).toContain("browser skipped");
  expect(r.read("cold-1/commands.log")).not.toContain("disable-user");
}, 25000);
test("busy emulator port prevents even starting adb", async () => {
  const busy = Bun.serve({
    port,
    hostname: "127.0.0.1",
    fetch: () => new Response(),
  });
  try {
    const r = await invoke("busy");
    expect(r.code).toBe(1);
    expect(r.err).toContain("already in use");
    expect(existsSync(join(r.run, "cold-1/adb.log"))).toBeFalse();
  } finally {
    busy.stop(true);
  }
});
test("host failure before adb leaves a bounded log", async () => {
  const r = await invoke("early");
  expect(r.code).toBe(1);
  expect(existsSync(join(r.run, "cold-1/.android/adbkey"))).toBeFalse();
  expect(r.read("cold-1/emulator.log").slice(-60)).toContain(
    "failed before adbd",
  );
  expect(statSync(join(r.run, "cold-1/emulator.log")).size).toBeLessThanOrEqual(
    128 * 1024,
  );
});
for (const [mode, error] of [
  ["wrong", "identity mismatch"],
  ["lax", "enforcing"],
  ["wizard", "ambiguous"],
  ["stale", "Reboot timeout"],
  ["crash", "Fatal error"],
]) {
  test(
    "reject " + mode,
    async () => {
      const r = await invoke(mode);
      expect(r.code).toBe(1);
      expect(r.err).toContain(error);
      const logs = r.read("cold-1/failure.log");
      expect(logs).toContain("Example error");
      expect(logs).not.toContain("should-be-omitted");
      if (mode === "wrong")
        expect(r.read("cold-1/commands.log")).not.toContain("shell am start");
    },
    20000,
  );
}

test("a missing public key stops launch and removes the private key", async () => {
  const r = await invoke("missing-key");
  expect(r.code).toBe(1);
  expect(existsSync(join(r.run, "cold-1/.android/adbkey"))).toBeFalse();
  expect(existsSync(join(r.run, "cold-1/commands.log"))).toBeFalse();
});

for (const [mode, error] of [
  ["reject-load", "Snapshot load rejected"],
  ["stale-marker", "Snapshot did not rewind userdata"],
  ["disk-only", "Snapshot marker returned after reboot"],
])
  test(
    "reject failed snapshot restore: " + mode,
    async () => {
      const r = await invoke(mode, "--boots", "1", "--restore-snapshot");
      expect(r.code).not.toBe(0);
      expect(r.summary.error).toContain(error);
      const commands = r.read("cold-1/commands.log");
      expect(commands.match(/snapshot load clean/g)).toHaveLength(1);
      if (mode !== "disk-only")
        expect(commands).not.toContain("android.settings.SETTINGS");
      expect(commands).not.toContain("install -t");
    },
    60000,
  );

test("wait for the provisioned launcher after reboot without another setup change", async () => {
  const r = await invoke("transient-wizard", "--boots", "1", "--provision");
  expect(r.code, r.err).toBe(0);
  expect(r.read("cold-1/events.json")).toContain("waiting for launcher");
  expect(r.read("cold-1/commands.log").match(/pm disable-user/g)).toHaveLength(
    1,
  );
}, 45000);

test("fail when provisioning did not persist without disabling the wizard again", async () => {
  const r = await invoke("lost-provision", "--boots", "1", "--provision");
  expect(r.code).not.toBe(0);
  expect(r.summary.error).toContain("Test provisioning did not survive reboot");
  expect(r.read("cold-1/commands.log").match(/pm disable-user/g)).toHaveLength(
    1,
  );
}, 45000);

test("reject mixed, unverified or ambiguous Lineage debug requests before launch", async () => {
  const probe = ["--wireguard", "DIR", "--debug-settings", "DIR"];
  const suite = [...probe, "--boots", "1", "--provision", "--checksums", "DIR"];
  for (const args of [
    ["--debug-settings", ""],
    ["--wireguard", "DIR"],
    ["--debug-settings", "DIR"],
    [...probe, "--boots", "1", "--provision"],
    [...probe, "--boots", "1", "--checksums", "DIR"],
    [...probe, "--provision", "--checksums", "DIR"],
    [...suite, "--restore-snapshot"],
    [...suite, "--snapshot"],
    [...suite, "--linked", "DIR"],
  ])
    await invoke("invalid-debug", ...args);
});

test("never disable the wizard during a setup transition", async () => {
  const r = await invoke("busy-wizard", "--boots", "1", "--provision");
  expect(r.code).not.toBe(0);
  expect(r.summary.error).toContain("Setup Wizard did not settle at Welcome");
  const commands = r.read("cold-1/commands.log");
  expect(commands).not.toContain("disable-user");
  expect(commands).not.toContain("settings put");
}, 25000);

test("--wg-users requires both explicit fixture directories", async () => {
  const boot = [
    "--wg-users",
    "--boots",
    "1",
    "--provision",
    "--checksums",
    "DIR",
  ];
  for (const args of [
    [],
    ["--wireguard", "DIR"],
    ["--debug-settings", "DIR"],
    ["--wireguard", "", "--debug-settings", "DIR"],
    ["--wireguard", "DIR", "--debug-settings", ""],
  ])
    await invoke("invalid-wg-users", ...boot, ...args);
});

for (const flag of [
  "interrupt",
  "profile-users",
  "jelly-selection",
  "wg-users",
])
  test("require dedicated Lineage guest for --" + flag, async () => {
    const probe =
      flag === "wg-users"
        ? ["--wg-users", "--wireguard", "DIR", "--debug-settings", "DIR"]
        : ["--" + flag, "DIR"];
    const suite = [
      ...probe,
      "--boots",
      "1",
      "--provision",
      "--checksums",
      "DIR",
    ];
    for (const args of [
      ...(flag === "wg-users" ? [] : [["--" + flag, ""]]),
      [...probe, "--boots", "1", "--provision"],
      [...probe, "--boots", "1", "--checksums", "DIR"],
      [...probe, "--provision", "--checksums", "DIR"],
      [...suite, "--restore-snapshot"],
      [...suite, "--snapshot"],
      [...suite, "--panel", "DIR"],
      [...suite, "STOCK"],
      [...suite, "--power"],
      [...suite, "--assist-role"],
      [...suite, "--fixtures", "DIR"],
      [...suite, "--phone-use", "DIR"],
      [...suite, "--wg-manager", "DIR"],
      [...probe, "--boots", "2", "--provision", "--checksums", "DIR"],
      ...(flag === "interrupt" ? [[...suite, "--profile-users", "DIR"]] : []),
      [...suite, "--linked", "DIR"],
      [...suite, "--selection-menu", "DIR"],
      ...(flag === "jelly-selection"
        ? []
        : [[...suite, "--jelly-selection", "DIR"]]),
      ...(flag === "wg-users"
        ? [
            [...suite, "--interrupt", "DIR"],
            [...suite, "--profile-users", "DIR"],
          ]
        : [[...suite, "--wireguard", "DIR", "--debug-settings", "DIR"]]),
    ])
      await invoke("invalid-" + flag, ...args);
  });

test("live model calls need an explicit pinned project and a dedicated run", async () => {
  for (const args of [
    ["--manual-t3"],
    ["--visual-t3"],
    ["--live-t3", "bad"],
    [
      "--live-t3",
      "mcp:11111111-1111-1111-1111-111111111111",
      "--jelly-selection",
      "DIR",
      "--boots",
      "1",
      "--provision",
      "--checksums",
      "DIR",
    ],
  ])
    await invoke("invalid-live-t3", ...args);
  await invoke("invalid-photo-picker", "--photo-picker");
  await invoke(
    "invalid-photo-picker",
    "--photo-picker",
    "--live-t3",
    "bad",
    "--jelly-selection",
    "DIR",
    "--boots",
    "1",
    "--provision",
    "--checksums",
    "DIR",
  );
});

test("screen questions require a dedicated checksummed phone and isolated model path", async () => {
  await invoke(
    "invalid-ask-screen",
    "--ask-screen",
    "--provision",
    "--boots",
    "1",
  );
  await invoke(
    "invalid-ask-screen",
    "--ask-screen",
    "--provision",
    "--boots",
    "1",
    "--checksums",
    "FILE",
    "--live-t3",
    "lab",
  );
  await invoke("invalid-ask-screen", "STOCK", "--ask-screen");
  await invoke("invalid-agent-mode", "--agent-mode");
});

test("Phone Use needs an isolated fixture and a single recognized mode", async () => {
  const args = [
    "--boots",
    "1",
    "--provision",
    "--checksums",
    "FILE",
    "--jelly-selection",
    "DIR",
  ];
  await invoke("invalid-phone-agent", "--phone-agent", "offline");
  await invoke("invalid-phone-agent", ...args, "--phone-agent", "unknown");
  await invoke(
    "invalid-phone-agent",
    ...args,
    "--phone-agent",
    "parcel",
    "--ask-screen",
  );
});

test("the local phone check cannot share a remote runner or silently request debugging", async () => {
  await invoke("invalid-restart-runtime", "--restart-runtime", "DIR");
  await invoke("invalid-this-phone", "--this-phone");
  for (const conflict of [
    ["--ask-screen"],
    ["--photo-picker"],
    ["--live-t3", "lab"],
    ["--local-agent", "DIR"],
    ["--phone-agent", "theme"],
  ])
    await invoke(
      "invalid-this-phone",
      "--this-phone",
      "--jelly-selection",
      "DIR",
      "--provision",
      "--boots",
      "1",
      "--checksums",
      "DIR",
      ...conflict,
    );
});
