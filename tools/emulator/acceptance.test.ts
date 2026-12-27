import { expect, test } from "bun:test";
import {
  mkdirSync,
  mkdtempSync,
  renameSync,
  symlinkSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { checkEvidence, type Options } from "./acceptance";

type Event = { step: string; elapsedMs: number; [key: string]: any };
type Run = { summary: Record<string, any>; cold: Event[][] };
const names = [
  "system-qemu.img",
  "vendor-qemu.img",
  "ramdisk-qemu.img",
  "kernel-ranchu",
];
const secret = "private-value";
const lineagePrint =
  "test/lineage_sdk_phone_x86_64/emu64x:17/id/1:userdebug/test-keys";

function fixture(
  mode: "stock" | "lineage" | "integrated",
  withPanel = mode === "integrated",
): Run {
  const stock = mode === "stock";
  const source = stock ? "stock sideload" : "system image";
  const fingerprint = stock ? "test/sdk/emu:17/id/1:user/keys" : lineagePrint;
  const browser = stock ? "org.chromium.webview_shell" : "org.lineageos.jelly";
  const launcher = "com.android.launcher3";
  const started = Date.now();
  const cold = [1, 2].map((n) => {
    const events: Event[] = [];
    const add = (step: string, data: object = {}) =>
      events.push({ step, elapsedMs: events.length * 100, ...data });
    const addPanel = (phase: string, cases: string) =>
      add("local panel " + phase, { passed: cases.split(",") });
    const boot = (step: string, id: number) => {
      add(step, {
        id: `00000000-0000-4000-8000-00000000000${id}`,
        durationMs: 100,
      });
      add("identity", {
        fingerprint,
        product: stock ? "sdk" : "lineage_sdk_phone_x86_64",
        abi: "x86_64",
        version: stock ? "" : "24.0",
        type: stock ? "user" : "userdebug",
        api: "37",
        qemu: "1",
        selinux: "Enforcing",
      });
    };
    const panel = withPanel && n === 2;
    add("launch", { argv: [secret, "-wipe-data", "-no-snapshot-load"] });
    boot("boot", n * 2);
    add("home", { pkg: launcher });
    if (n === 2) add("snapshot", { name: "clean" });
    add("settings", { pkg: "com.android.settings" });
    add("network", { host: "10.0.2.2", durationMs: 5 });
    add("browser", { pkg: browser });
    add("browser fixture", { requested: true });
    add("system_server stable", { pid: "600" });
    add("crash buffer checked");
    if (panel) {
      if (stock)
        add("installed APK", {
          name: "JesusAssistant.apk",
          sha256: "1".repeat(64),
        });
      add("installed APK", { name: "PanelTests.apk", sha256: "0".repeat(64) });
      add("assistant location", { phase: "before", source });
      add("assistant role active", { mode: "panel" });
      for (const [from, pkg] of [
        ["home", launcher],
        ["settings", "com.android.settings"],
        ["browser", browser],
      ])
        add("assist key", { from, pkg, returned: true });
      add("assistant role restored");
      addPanel(
        "before reboot",
        "offline,stop,retry,threads,cancel,approve,pending,quoted,source",
      );
      add("crash buffer checked");
    }
    boot("reboot", n * 2 + 1);
    add("after-reboot", { pkg: launcher });
    add("crash buffer checked");
    if (panel) {
      add("assistant location", { phase: "after", source });
      addPanel(
        "after reboot",
        "reboot,drafts,history,no_replay,paired,omitted",
      );
      addPanel(
        "share",
        "resolve,reject,discard,leave,confirm,isolated,readonly",
      );
      addPanel(
        "selection",
        "resolve,reject,discard,leave,confirm,result,isolated,instruction",
      );
      add("crash buffer checked");
    }
    add("passed");
    return events;
  });
  return {
    cold,
    summary: {
      dir: "/nonexistent/" + secret,
      image: stock
        ? {
            kind: "stock",
            target: "android-37.0",
            tag: "default",
            fingerprint: "",
          }
        : {
            kind: "lineage",
            target: "android-37",
            tag: "lineage",
            fingerprint,
          },
      images: stock
        ? {}
        : Object.fromEntries(names.map((v, i) => [v, String(i).repeat(64)])),
      ...(withPanel && { panel: "/nonexistent/" + secret }),
      timeout: 180,
      boots: 2,
      snapshot: true,
      passed: 2,
      error: "",
      started: new Date(started).toISOString(),
      finished: new Date(started + 9000).toISOString(),
    },
  };
}

function save(run: Run) {
  const dir = mkdtempSync(join(tmpdir(), "acceptance-"));
  writeFileSync(join(dir, "summary.json"), JSON.stringify(run.summary));
  run.cold.forEach((events, i) => {
    mkdirSync(join(dir, `cold-${i + 1}`));
    writeFileSync(
      join(dir, `cold-${i + 1}/events.json`),
      JSON.stringify(events),
    );
  });
  if (run.summary.image?.kind === "lineage" && run.summary.images)
    writeFileSync(
      join(dir, "receipt"),
      names.map((name) => run.summary.images[name] + "  " + name).join("\n") +
        "\n",
    );
  return dir;
}
const pick = (run: Run, cold: number, step: string, nth = 0) =>
  run.cold[cold - 1].filter((e) => e.step === step)[nth];
const drop = (run: Run, cold: number, step: string, nth = 0) => {
  const events = run.cold[cold - 1];
  events.splice(events.indexOf(pick(run, cold, step, nth)), 1);
};
function provision(run: Run, persisted = true) {
  run.summary.provision = true;
  for (const events of run.cold) {
    const insert = (step: string, before: string) => {
      const index = events.findIndex((e) => e.step === before);
      events.splice(index, 0, { step, elapsedMs: events[index].elapsedMs });
    };
    insert("test provisioning", "home");
    if (persisted) insert("test provisioning persisted", "after-reboot");
  }
}

function powered() {
  const run = fixture("integrated");
  run.summary.power = true;
  const events = run.cold[1];
  for (const key of events.filter((e) => e.step === "assist key")) {
    events.splice(events.indexOf(key) + 1, 0, {
      ...key,
      step: "assistant shortcut",
      keys: "META_LEFT+SPACE",
    });
  }
  const browser = pick(run, 2, "assist key", 2);
  const elapsedMs = browser.elapsedMs;
  const original = () => ({
    stored: { long: null, chord: "1" },
    effective: { long: "1", chord: "1" },
  });
  events.splice(
    events.indexOf(browser),
    0,
    { step: "power settings before", elapsedMs, ...original() },
    {
      step: "power long press assigned",
      elapsedMs,
      powerMenu: "power + volume up",
      stored: { long: "5", chord: "2" },
      effective: { long: "5", chord: "2" },
    },
    { step: "power long press", elapsedMs, from: "settings", returned: true },
    { step: "power settings restored", elapsedMs, ...original() },
  );
  return run;
}

function rejects(
  mode: "stock" | "lineage" | "integrated",
  message: string,
  change: (run: Run) => void,
) {
  const run = fixture(mode);
  change(run);
  const dir = save(run);
  const result = checkEvidence(dir, {
    checksums: mode === "integrated" ? join(dir, "receipt") : undefined,
    stock: mode === "stock",
    integrated: mode === "integrated",
  });
  expect(result.ok, message).toBe(false);
  if (!result.ok) expect(result.failures.join("\n")).toContain(message);
  expect(JSON.stringify(result)).not.toContain(secret);
}

test("accept complete runs in their own mode only", () => {
  const stock = save(fixture("stock"));
  const lineage = save(fixture("lineage"));
  const integrated = save(fixture("integrated"));
  expect(checkEvidence(stock, { stock: true })).toEqual({
    ok: true,
    kind: "stock",
    integrated: false,
    receipt: false,
    snapshot: true,
    restored: false,
    linked: false,
    power: false,
    provision: false,
    provisionPersisted: false,
    boots: [
      { bootMs: 100, rebootMs: 100, totalMs: 1400 },
      { bootMs: 100, rebootMs: 100, totalMs: 1500 },
    ],
    notChecked: [],
  });
  expect(checkEvidence(lineage)).toMatchObject({ ok: true, kind: "lineage" });
  expect(checkEvidence(integrated, { integrated: true }).ok).toBeFalse();
  expect(checkEvidence(lineage, { requireRestore: true }).ok).toBeFalse();
  expect(
    checkEvidence(integrated, {
      integrated: true,
      checksums: join(integrated, "receipt"),
    }),
  ).toMatchObject({
    ok: true,
    integrated: true,
    notChecked: [],
  });
  expect(checkEvidence(integrated)).toMatchObject({ notChecked: ["panel"] });
  const wrong: [string, Options][] = [
    [stock, {}],
    [lineage, { stock: true }],
    [lineage, { integrated: true }],
    [integrated, { stock: true, integrated: true }],
    [stock, { stock: true, checksums: "x" }],
  ];
  for (const [dir, options] of wrong)
    expect(checkEvidence(dir, options).ok).toBe(false);
});

test("check provisioning once before Home on each cold boot, with optional reboot readback", () => {
  for (const persisted of [false, true]) {
    const run = fixture("lineage");
    provision(run, persisted);
    expect(checkEvidence(save(run), { requireProvision: true })).toMatchObject({
      ok: true,
      provision: true,
      provisionPersisted: persisted,
      notChecked: [],
    });
  }
  for (const cold of [1, 2]) {
    for (const step of ["test provisioning", "test provisioning persisted"]) {
      rejects("lineage", "provisioning", (run) => {
        provision(run);
        drop(run, cold, step);
      });
      rejects("lineage", "provisioning", (run) => {
        provision(run);
        const events = run.cold[cold - 1];
        events.splice(-1, 0, { step, elapsedMs: events.at(-1)!.elapsedMs });
      });
      rejects("lineage", "provisioning", (run) => {
        provision(run);
        const events = run.cold[cold - 1];
        drop(run, cold, step);
        events.splice(-1, 0, { step, elapsedMs: events.at(-1)!.elapsedMs });
      });
    }
  }
  rejects("lineage", "unexpected provisioning", (run) => {
    provision(run);
    run.summary.provision = false;
  });
  rejects(
    "lineage",
    "invalid provisioning",
    (run) => (run.summary.provision = secret),
  );
  rejects("stock", "invalid provisioning", provision);
  rejects("integrated", "provisioning persistence", (run) =>
    provision(run, false),
  );
});

test("check power in the temporary panel role and preserve absent or explicit settings", () => {
  const run = powered();
  const dir = save(run);
  expect(checkEvidence(dir, { requirePower: true })).toMatchObject({
    ok: true,
    power: true,
    notChecked: ["panel"],
  });
  expect(
    checkEvidence(dir, { integrated: true, checksums: join(dir, "receipt") }),
  ).toMatchObject({
    ok: true,
    power: true,
    notChecked: [],
  });
  for (const step of ["power settings before", "power settings restored"]) {
    const e = pick(run, 2, step);
    e.stored = { long: "5", chord: null };
    e.effective = { long: "5", chord: "2" };
  }
  expect(checkEvidence(save(run)).ok).toBeTrue();
});

test("reject power events outside the Assist sequence, incomplete or replayed", () => {
  const reject = (change: (run: Run) => void) => {
    const run = powered();
    change(run);
    const result = checkEvidence(save(run));
    expect(result.ok).toBeFalse();
    expect(JSON.stringify(result)).not.toContain(secret);
  };
  for (const step of [
    "power settings before",
    "power long press assigned",
    "power long press",
    "power settings restored",
    "assistant role active",
    "assistant role restored",
  ]) {
    reject((run) => drop(run, 2, step));
    reject((run) => {
      const event = pick(run, 2, step);
      run.cold[1].splice(run.cold[1].indexOf(event), 0, event);
    });
  }
  reject((run) => (run.summary.power = false));
  reject((run) => (run.summary.power = secret));
  reject((run) => delete run.summary.panel);
  reject((run) => (pick(run, 2, "assistant role active").mode = "fixture"));
  reject((run) => drop(run, 2, "crash buffer checked", 1));
  reject((run) =>
    run.cold[0].splice(-1, 0, {
      ...pick(run, 2, "power long press"),
      elapsedMs: run.cold[0].at(-1)!.elapsedMs,
    }),
  );
  reject((run) => {
    const events = run.cold[1];
    const index = events.indexOf(pick(run, 2, "power long press"));
    [events[index], events[index - 1]] = [events[index - 1], events[index]];
  });
  reject((run) => {
    const events = run.cold[1];
    const browser = pick(run, 2, "assist key", 2);
    drop(run, 2, "assist key", 2);
    events.splice(
      events.indexOf(pick(run, 2, "power settings before")),
      0,
      browser,
    );
  });
});

test("require one guarded shortcut per source in the powered Lineage sequence", () => {
  const step = "assistant shortcut";
  const reject = (change: (run: Run) => void) => {
    const run = powered();
    change(run);
    const result = checkEvidence(save(run));
    expect(result.ok).toBeFalse();
    expect(JSON.stringify(result)).not.toContain(secret);
  };
  for (let n = 0; n < 3; n++) {
    reject((run) => drop(run, 2, step, n));
    reject((run) => {
      const event = pick(run, 2, step, n);
      run.cold[1].splice(run.cold[1].indexOf(event), 0, event);
    });
    for (const patch of [
      { keys: secret },
      { from: secret },
      { pkg: secret },
      { returned: false },
    ])
      reject((run) => Object.assign(pick(run, 2, step, n), patch));
    reject((run) => {
      const events = run.cold[1];
      const index = events.indexOf(pick(run, 2, step, n));
      [events[index], events[index - 1]] = [events[index - 1], events[index]];
    });
  }
  reject((run) => {
    const events = run.cold[1];
    const event = pick(run, 2, step, 1);
    drop(run, 2, step, 1);
    events.splice(
      events.indexOf(pick(run, 2, "power settings before")) + 1,
      0,
      event,
    );
  });
  reject((run) =>
    run.cold[0].splice(-1, 0, {
      ...pick(run, 2, step),
      elapsedMs: run.cold[0].at(-1)!.elapsedMs,
    }),
  );
  const unpowered = fixture("integrated");
  const home = pick(unpowered, 2, "assist key");
  unpowered.cold[1].splice(
    unpowered.cold[1].indexOf(home) + 1,
    0,
    pick(powered(), 2, step),
  );
  expect(checkEvidence(save(unpowered)).ok).toBeFalse();
});

test("reject incorrect power policy, stored settings, invocation or cleanup", () => {
  const cases: [string, object][] = [
    ["power settings before", { stored: null }],
    ["power settings before", { effective: { long: "5", chord: "2" } }],
    ["power long press assigned", { powerMenu: secret }],
    ["power long press assigned", { effective: { long: "5", chord: "1" } }],
    ["power long press assigned", { stored: { long: null, chord: "2" } }],
    ["power long press", { from: secret }],
    ["power long press", { returned: false }],
    ["power settings restored", { stored: { long: "1", chord: "1" } }],
    ["power settings restored", { stored: { long: null, chord: null } }],
    ["power settings restored", { effective: { long: "5", chord: "1" } }],
  ];
  for (const [step, data] of cases) {
    const run = powered();
    Object.assign(pick(run, 2, step), data);
    expect(checkEvidence(save(run))).toEqual({
      ok: false,
      failures: ["cold-2: invalid power test or restoration"],
    });
  }
  for (const long of ["0", 1, null, undefined]) {
    const run = powered();
    for (const step of ["power settings before", "power settings restored"])
      pick(run, 2, step).effective.long = long;
    expect(checkEvidence(save(run)).ok).toBeFalse();
  }
});

test("require a verified rewind at Home when restore was requested", () => {
  const restored = () => {
    const run = fixture("lineage");
    const events = run.cold[1];
    const snapshot = pick(run, 2, "snapshot");
    events.splice(
      events.indexOf(snapshot) + 1,
      0,
      {
        step: "snapshot restored",
        name: "clean",
        elapsedMs: snapshot.elapsedMs + 25,
        id: pick(run, 2, "boot").id,
        pid: "600",
        marker: "absent",
        durationMs: 20,
      },
      {
        step: "after-restore",
        pkg: "com.android.launcher3",
        elapsedMs: snapshot.elapsedMs + 50,
      },
      { step: "crash buffer checked", elapsedMs: snapshot.elapsedMs + 75 },
    );
    events.splice(events.indexOf(pick(run, 2, "after-reboot")) + 1, 0, {
      step: "snapshot disk verified",
      marker: "absent",
      elapsedMs: pick(run, 2, "after-reboot").elapsedMs,
    });
    run.summary.restoreSnapshot = true;
    return run;
  };
  expect(checkEvidence(save(restored()))).toMatchObject({
    ok: true,
    restored: true,
    notChecked: [],
  });
  for (const key of ["name", "id", "pid", "marker", "durationMs"]) {
    const run = restored();
    pick(run, 2, "snapshot restored")[key] = secret;
    expect(checkEvidence(save(run)).ok).toBeFalse();
  }
  for (const key of [
    "snapshot",
    "snapshot restored",
    "after-restore",
    "snapshot disk verified",
    "crash buffer checked",
  ]) {
    const run = restored();
    drop(run, 2, key);
    expect(checkEvidence(save(run)).ok).toBeFalse();
  }
  const run = restored();
  run.summary.restoreSnapshot = false;
  expect(checkEvidence(save(run)).ok).toBeFalse();
  const plain = fixture("lineage");
  drop(plain, 2, "snapshot");
  plain.summary.snapshot = false;
  expect(checkEvidence(save(plain))).toMatchObject({
    ok: true,
    snapshot: false,
    restored: false,
    linked: false,
  });
});

test("reject an incomplete or altered summary", () => {
  const cases: [string, (s: Run["summary"]) => void][] = [
    ["two passed cold boots", (s) => (s.passed = 1)],
    ["two passed cold boots", (s) => (s.boots = 1)],
    ["reported an error", (s) => (s.error = secret)],
    ["finish times", (s) => delete s.finished],
    ["finish times", (s) => (s.finished = s.started)],
    ["snapshot setting", (s) => delete s.snapshot],
    ["invalid timeout", (s) => (s.timeout = 0)],
    ["image identity", (s) => (s.image.fingerprint = secret)],
    ["image hashes", (s) => delete s.images],
    ["image hashes", (s) => delete s.images["kernel-ranchu"]],
    ["image hashes", (s) => (s.images["kernel-ranchu"] = secret)],
    ["image hashes", (s) => (s.images[secret] = "0".repeat(64))],
    ["unexpected format", (s) => (s.image = null)],
  ];
  for (const [message, change] of cases)
    rejects("lineage", message, (run) => change(run.summary));
});

test("require every core step once, in order, on both boots", () => {
  for (const cold of [1, 2]) {
    for (const step of new Set(fixture("lineage").cold[0].map((e) => e.step))) {
      rejects("lineage", `cold-${cold}: `, (run) => drop(run, cold, step));
      if (step !== "crash buffer checked")
        rejects("lineage", "near", (run) =>
          run.cold[cold - 1].splice(1, 0, {
            ...pick(run, cold, step),
            elapsedMs: 0,
          }),
        );
    }
    rejects("lineage", "crash check after reboot", (run) =>
      drop(run, cold, "crash buffer checked", 1),
    );
  }
  rejects("lineage", "near 'home'", (run) => {
    const home = pick(run, 1, "home"),
      settings = pick(run, 1, "settings");
    [home.step, settings.step] = [settings.step, home.step];
  });
  rejects("lineage", "recorded a failure", (run) =>
    run.cold[1].push({ step: "failed", elapsedMs: 9999, error: secret }),
  );
  rejects("lineage", "out of place", (run) =>
    run.cold[1].push({ step: "extra", elapsedMs: 9999 }),
  );
});

test("reject altered boot, identity and application evidence", () => {
  const cases: [string, string, number, object][] = [
    ["clean cold boot", "launch", 0, { argv: ["-wipe-data"] }],
    ["invalid boot ID", "boot", 0, { id: secret }],
    ["boot duration", "boot", 0, { durationMs: 101.5 }],
    ["boot duration", "boot", 0, { durationMs: 5000 }],
    ["reboot duration", "reboot", 0, { durationMs: 103 }],
    ["reboot duration", "reboot", 0, { durationMs: 0 }],
    ["times go backwards", "network", 0, { elapsedMs: 1 }],
    ["event format", "network", 0, { elapsedMs: secret }],
    ["not enforcing after boot", "identity", 0, { selinux: "Permissive" }],
    ["not enforcing after reboot", "identity", 1, { selinux: "Permissive" }],
    ["fingerprint changed", "identity", 1, { fingerprint: secret }],
    ["mismatch after reboot", "identity", 1, { product: "sdk" }],
    ["mismatch after boot", "identity", 0, { version: "" }],
    ["mismatch after boot", "identity", 0, { type: "user" }],
    ["mismatch after boot", "identity", 0, { api: "36" }],
    ["mismatch after boot", "identity", 0, { qemu: "" }],
    ["mismatch after boot", "identity", 0, { abi: "arm64-v8a" }],
    ["launcher", "home", 0, { pkg: secret }],
    ["launcher", "after-reboot", 0, { pkg: secret }],
    ["Settings", "settings", 0, { pkg: secret }],
    ["unexpected browser", "browser", 0, { pkg: secret }],
    ["local fixture", "browser fixture", 0, { requested: false }],
    ["loopback", "network", 0, { host: secret }],
    ["system_server", "system_server stable", 0, { pid: "" }],
  ];
  for (const cold of [1, 2])
    for (const [message, step, nth, data] of cases)
      rejects("lineage", message, (run) =>
        Object.assign(pick(run, cold, step, nth), data),
      );
  rejects("lineage", "reused reboot ID", (run) => {
    pick(run, 1, "reboot").id = pick(run, 1, "boot").id;
  });
  rejects("lineage", "cold-2: reused boot ID", (run) => {
    pick(run, 2, "boot").id = pick(run, 1, "reboot").id;
  });
  // Stock has no summary fingerprint, so only the comparison catches this.
  rejects("stock", "near 'browser'", (run) => {
    pick(run, 2, "browser").step = "browser skipped";
  });
  rejects("stock", "fingerprint changed", (run) => {
    pick(run, 2, "identity", 1).fingerprint = secret;
  });
  rejects("stock", "mismatch", (run) => {
    pick(run, 2, "identity").version = "24.0";
  });
  rejects("stock", "mismatch", (run) => {
    run.summary.image.target = "android-36.0";
  });
  rejects("lineage", "clean snapshot", (run) => {
    pick(run, 2, "snapshot").name = secret;
  });
});

for (const [step, marker] of [
  ["local panel before reboot", "quoted"],
  ["local panel before reboot", "source"],
  ["local panel after reboot", "paired"],
  ["local panel after reboot", "omitted"],
  ["local panel share", "readonly"],
  ["local panel selection", "instruction"],
] as const) {
  test(`reject integrated evidence missing only ${marker}`, () => {
    rejects("integrated", `incomplete ${step} checks`, (run) => {
      const passed: string[] = pick(run, 2, step).passed;
      expect(passed).toContain(marker);
      passed.splice(passed.indexOf(marker), 1);
    });
  });
}

test("require the built-in assistant and all panel evidence", () => {
  const steps = [
    "assistant role active",
    "assist key",
    "assistant role restored",
    "local panel before reboot",
    "local panel after reboot",
    "local panel share",
    "local panel selection",
    "assistant location",
  ];
  for (const step of steps)
    rejects("integrated", "panel step", (run) => drop(run, 2, step));
  rejects("integrated", "panel step", (run) =>
    drop(run, 2, "assistant location", 1),
  );
  rejects("integrated", "--panel", (run) => delete run.summary.panel);
  const cases: [string, string, number, object][] = [
    ["sideloaded", "assistant location", 0, { source: "stock sideload" }],
    ["sideloaded", "assistant location", 1, { source: "stock sideload" }],
    ["before and after", "assistant location", 1, { phase: "before" }],
    ["sideloaded", "installed APK", 0, { name: "JesusAssistant.apk" }],
    ["sideloaded", "installed APK", 0, { name: "" }],
    ["local panel", "assistant role active", 0, { mode: "fixture" }],
    ["from home", "assist key", 0, { returned: false }],
    ["from settings", "assist key", 1, { from: "home" }],
    ["from browser", "assist key", 2, { pkg: secret }],
    ["incomplete", "local panel before reboot", 0, { passed: ["threads"] }],
    ["incomplete", "local panel after reboot", 0, { passed: [] }],
    ["incomplete", "local panel share", 0, { passed: "isolated" }],
    ["incomplete", "local panel selection", 0, { passed: ["resolve"] }],
  ];
  for (const [message, step, nth, data] of cases)
    rejects("integrated", message, (run) =>
      Object.assign(pick(run, 2, step, nth), data),
    );
  rejects("integrated", "sideloaded", (run) => {
    const events = run.cold[0];
    events.splice(-1, 0, {
      step: "installed APK",
      elapsedMs: events.at(-1)!.elapsedMs,
      name: "JesusAssistant.apk",
    });
  });
  for (const nth of [1, 3])
    rejects("integrated", "after panel tests", (run) =>
      drop(run, 2, "crash buffer checked", nth),
    );
});

const panelRow = "0".repeat(64) + "  PanelTests.apk";
const assistantRow = "1".repeat(64) + "  JesusAssistant.apk";
const linkedRow = "2".repeat(64) + "  LinkedTests.apk";
const stockRows = [panelRow, assistantRow];

function checkPanel(run: Run, rows?: string[], options?: Options) {
  const dir = save(run);
  const panelChecksums = join(dir, secret);
  if (rows) writeFileSync(panelChecksums, rows.join("\n") + "\n");
  return checkEvidence(dir, {
    ...(run.summary.image.kind === "stock"
      ? { stock: true }
      : { integrated: true, checksums: join(dir, "receipt") }),
    ...(rows && { panelChecksums }),
    ...options,
  });
}

function expectRejected(result: ReturnType<typeof checkEvidence>) {
  expect(result.ok).toBeFalse();
  expect(JSON.stringify(result)).not.toContain(secret);
}

function insertBefore(run: Run, cold: number, before: string, event: Event) {
  const events = run.cold[cold - 1];
  const target = pick(run, cold, before);
  events.splice(events.indexOf(target), 0, {
    ...event,
    elapsedMs: target.elapsedMs,
  });
}

test("verify panel APKs only in explicit integrated or stock panel runs", () => {
  const integrated = fixture("integrated");
  expect(checkPanel(integrated, [panelRow])).toMatchObject({
    ok: true,
    integrated: true,
    receipt: true,
    panelReceipt: true,
    notChecked: [],
  });
  expectRejected(checkPanel(integrated, [panelRow], { integrated: false }));
  expectRejected(checkPanel(integrated, [panelRow], { checksums: undefined }));
  insertBefore(integrated, 2, "assistant location", {
    ...pick(integrated, 2, "installed APK"),
    name: "Other.apk",
  });
  expectRejected(checkPanel(integrated, [panelRow]));
  const stock = fixture("stock", true);
  expect(checkPanel(stock)).toMatchObject({ ok: true, notChecked: ["panel"] });
  expect(checkPanel(stock, stockRows)).toMatchObject({
    ok: true,
    integrated: false,
    panelReceipt: true,
    notChecked: [],
  });
  delete stock.summary.panel;
  expectRejected(checkPanel(stock, stockRows));
});

test("require exactly the trusted bare APK names and matching digests", () => {
  const run = fixture("integrated");
  for (const rows of [
    [],
    [secret],
    [panelRow.replace("  ", " ")],
    [panelRow.replace("Panel", "./Panel")],
    [panelRow.replace("Panel", "/" + secret + "/Panel")],
    [panelRow.replace(/^0/, "a")],
    [panelRow, panelRow],
    [panelRow, assistantRow],
    [panelRow, linkedRow],
    [panelRow, panelRow.replace("PanelTests", secret)],
  ])
    expectRejected(checkPanel(run, rows));
  for (const row of stockRows)
    expectRejected(checkPanel(fixture("stock", true), [row]));
});

test("require one valid integrated panel install and no stray panel steps", () => {
  rejects("integrated", "PanelTests.apk", (run) =>
    drop(run, 2, "installed APK"),
  );
  for (const sha256 of [undefined, "A".repeat(64), "0".repeat(63)])
    rejects("integrated", "PanelTests.apk", (run) => {
      pick(run, 2, "installed APK").sha256 = sha256;
    });
  const stray = ["installed APK", "assistant location", "local panel share"];
  for (const cold of [1, 2])
    for (const step of stray)
      rejects("integrated", `cold-${cold}: `, (run) =>
        insertBefore(run, cold, "system_server stable", pick(run, 2, step)),
      );
  for (const before of ["system_server stable", "assistant role active"])
    rejects("integrated", "PanelTests.apk", (run) => {
      const install = pick(run, 2, "installed APK");
      drop(run, 2, "installed APK");
      insertBefore(run, 2, before, install);
    });
  rejects("integrated", "before and after reboot", (run) => {
    const location = pick(run, 2, "assistant location", 1);
    drop(run, 2, "assistant location", 1);
    insertBefore(run, 2, "after-reboot", location);
  });
});

test("check stock sideload order, source and full panel evidence", () => {
  const reject = (change: (run: Run) => void) => {
    const run = fixture("stock", true);
    change(run);
    expectRejected(checkPanel(run, stockRows));
  };
  for (const nth of [0, 1]) {
    reject((run) => drop(run, 2, "installed APK", nth));
    reject((run) => {
      pick(run, 2, "installed APK", nth).sha256 = "f".repeat(64);
    });
    reject((run) => {
      pick(run, 2, "assistant location", nth).source = "system image";
    });
  }
  reject((run) => drop(run, 2, "assist key"));
  reject((run) => (pick(run, 2, "local panel share").passed = [secret]));
  reject((run) => {
    const assistant = pick(run, 2, "installed APK");
    drop(run, 2, "installed APK");
    insertBefore(run, 2, "assistant location", assistant);
  });
  for (const cold of [1, 2])
    reject((run) =>
      insertBefore(run, cold, "passed", {
        ...pick(run, 2, "installed APK"),
        name: secret + ".apk",
      }),
    );
});

test("compare recorded image hashes with an explicit receipt", () => {
  const run = fixture("lineage");
  const dir = save(run);
  const checksums = join(dir, "images.sha256");
  const lines = names.map((name) => `${run.summary.images[name]}  ${name}`);
  const verify = (rows: string[]) => {
    writeFileSync(checksums, rows.join("\n") + "\n");
    return checkEvidence(dir, { checksums });
  };
  expect(verify(lines)).toMatchObject({ ok: true, receipt: true });
  expect(verify([lines[0].replace(/^0/, "a"), ...lines.slice(1)])).toEqual({
    ok: false,
    failures: ["summary: checksum mismatch for system-qemu.img"],
  });
  for (const rows of [lines.slice(1), [...lines, lines[0]], [secret]])
    expect(verify(rows).ok).toBe(false);
  expect(checkEvidence(dir, { checksums: checksums + ".absent" }).ok).toBe(
    false,
  );
});

test("reject missing, malformed and redirected files", () => {
  const files = ["summary.json", "cold-1/events.json", "cold-2/events.json"];
  for (const file of files) {
    for (const text of ["", "{", "null", "[null]", '"' + secret + '"']) {
      const dir = save(fixture("lineage"));
      writeFileSync(join(dir, file), text);
      const result = checkEvidence(dir);
      expect(result.ok).toBe(false);
      expect(JSON.stringify(result)).not.toContain(secret);
    }
    const dir = save(fixture("lineage"));
    renameSync(join(dir, file), join(dir, "moved"));
    expect(checkEvidence(dir).ok).toBe(false);
    symlinkSync(join(dir, "moved"), join(dir, file));
    expect(checkEvidence(dir).ok).toBe(false);
  }
  const dir = save(fixture("lineage"));
  renameSync(join(dir, "cold-2"), join(dir, "moved"));
  symlinkSync(join(dir, "moved"), join(dir, "cold-2"));
  expect(checkEvidence(dir).ok).toBe(false);
});

test("report compact results and exit codes", () => {
  const cli = (...args: string[]) => {
    const child = Bun.spawnSync([
      process.execPath,
      join(import.meta.dir, "acceptance.ts"),
      ...args,
    ]);
    return {
      code: child.exitCode,
      out: child.stdout.toString(),
      err: child.stderr.toString(),
    };
  };
  const dir = save(fixture("stock"));
  const good = cli(dir, "--stock");
  expect(good.code).toBe(0);
  expect(JSON.parse(good.out).ok).toBe(true);
  expect(good.out).not.toContain(secret);
  const panel = save(fixture("stock", true));
  const args = [panel, "--stock", "--panel-checksums", join(panel, secret)];
  const missing = cli(...args);
  expect(missing.code).toBe(1);
  expect(missing.out + missing.err).not.toContain(secret);
  writeFileSync(join(panel, secret), stockRows.join("\n") + "\n");
  const verified = cli(...args);
  expect(verified.code).toBe(0);
  expect(JSON.parse(verified.out).panelReceipt).toBeTrue();
  const run = powered();
  provision(run);
  expect(cli(save(run), "--require-power", "--require-provision").code).toBe(0);
  const baseline = save(fixture("lineage"));
  for (const flag of ["--require-power", "--require-provision"])
    expect(cli(baseline, flag).code).toBe(1);
  const bad = cli(dir);
  expect(bad.code).toBe(1);
  expect(JSON.parse(bad.out).ok).toBe(false);
  for (const args of [
    [],
    [dir, dir],
    [dir, "--" + secret],
    [dir, "--stock", "--integrated"],
    [dir, "--stock", "--panel-checksums"],
    [dir, "--panel-checksums", secret],
  ]) {
    const result = cli(...args);
    expect(result.code).toBe(2);
    expect(result.err).toStartWith("Use acceptance.ts");
    expect(result.err).not.toContain(secret);
  }
});

function linkedRequests(elapsedMs: number) {
  return {
    step: "Linked requests",
    elapsedMs,
    host: "loopback fixture",
    localNetwork: "implicit",
    pids: [267, 300, 352],
    restored: "UNCERTAIN",
    followupRestored: "UNCERTAIN",
    deliveries: 1,
    methods: [
      "t3_environment_links",
      "t3_project_list",
      "t3_thread_launch",
      "t3_thread_list",
      "t3_thread_send",
      "t3_thread_send",
      "t3_thread_read",
    ],
    passed: [
      "links",
      "projects",
      "lost",
      "restore",
      "reconcile",
      "followup_lost",
      "restore_followup",
      "retry",
      "read",
    ],
  };
}

test("verify LinkedTests only between panel selection and linked requests", () => {
  const run = fixture("integrated");
  run.summary.linked = "/fixture";
  const selection = pick(run, 2, "local panel selection");
  run.cold[1].splice(-2, 0, linkedRequests(selection.elapsedMs));
  const install = {
    step: "installed APK",
    name: "LinkedTests.apk",
    sha256: "2".repeat(64),
    elapsedMs: selection.elapsedMs,
  };
  const rows = [linkedRow, panelRow];
  expectRejected(checkPanel(run, rows));
  for (const before of ["local panel selection", "passed"]) {
    insertBefore(run, 2, before, install);
    expectRejected(checkPanel(run, rows));
    drop(run, 2, "installed APK", 1);
  }
  insertBefore(run, 2, "Linked requests", install);
  expect(checkPanel(run, rows)).toMatchObject({ ok: true, linked: true });
  expectRejected(checkPanel(run, [panelRow]));
  expectRejected(checkPanel(run, [linkedRow.replace(/^2/, "a"), panelRow]));
});

test("require three linked processes, one launch and one delivery after retry", () => {
  const run = fixture("stock");
  run.summary.linked = "/fixture";
  const check = () => checkEvidence(save(run), { stock: true });
  expect(check().ok).toBeFalse();
  const events = run.cold[1];
  const linked = linkedRequests(pick(run, 2, "after-reboot").elapsedMs);
  events.splice(-2, 0, linked);
  expect(check()).toMatchObject({ ok: true, linked: true, notChecked: [] });
  for (const data of [
    { host: "other" },
    { pids: undefined },
    { pids: [1, 2] },
    { pids: [1, 2, 3, 4] },
    { pids: [1, 1, 2] },
    { pids: [1, 2, 1] },
    { pids: [1, 2, 2] },
    { pids: [1, 2, 0] },
    { pids: [1, 2, 3.5] },
    { restored: "SENDING" },
    { followupRestored: undefined },
    { followupRestored: "SENDING" },
    { deliveries: undefined },
    { deliveries: "1" },
    { deliveries: 0 },
    { deliveries: 2 },
    ...linked.passed.map((missing) => ({
      passed: linked.passed.filter((stage) => stage !== missing),
    })),
    { passed: [...linked.passed].reverse() },
    { methods: linked.methods.filter((_, i) => i !== 5) },
    { methods: [...linked.methods, "t3_thread_send"] },
    { methods: [...linked.methods, "t3_thread_launch"] },
  ]) {
    events.splice(-3, 1, { ...linked, ...data });
    expect(check().ok, JSON.stringify(data)).toBeFalse();
  }
  events.splice(-3, 1, linked, linked);
  expect(check().ok).toBeFalse();
  events.splice(-3, 2);
  expect(check().ok).toBeFalse();
});
