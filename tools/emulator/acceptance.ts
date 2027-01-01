// Offline check of a finished smoke run. Reads evidence only and never opens
// a path named inside it. Messages contain no values from the evidence.
import {
  closeSync,
  constants,
  fstatSync,
  lstatSync,
  openSync,
  readFileSync,
} from "node:fs";
import { join } from "node:path";
import { parseArgs } from "node:util";
import { product } from "./host";

type Json = Record<string, unknown>;
export type Options = {
  stock?: boolean;
  integrated?: boolean;
  checksums?: string;
  panelChecksums?: string;
  requireRestore?: boolean;
  requirePower?: boolean;
  requireProvision?: boolean;
};
export type Boot = { bootMs: number; rebootMs: number; totalMs: number };
export type Result =
  | {
      ok: true;
      kind: "lineage" | "stock";
      integrated: boolean;
      receipt: boolean;
      panelReceipt?: true;
      snapshot: boolean;
      restored: boolean;
      linked: boolean;
      power: boolean;
      provision: boolean;
      provisionPersisted: boolean;
      boots: Boot[];
      // Requested by the run, but outside this check.
      notChecked: string[];
    }
  | { ok: false; failures: string[] };

const images = [
  "system-qemu.img",
  "vendor-qemu.img",
  "ramdisk-qemu.img",
  "kernel-ranchu",
];
// Every step appears exactly once in this order. Other steps may be interleaved.
const core = [
  "launch",
  "boot",
  "identity",
  "home",
  "settings",
  "network",
  "browser",
  "browser fixture",
  "system_server stable",
  "reboot",
  "identity",
  "after-reboot",
  "passed",
];
const roleSteps = [
  "assistant role active",
  "assist key",
  "assist key",
  "assist key",
  "assistant role restored",
];
const powerSteps = [
  "power settings before",
  "power long press assigned",
  "power long press",
  "power settings restored",
];
const panelSteps = [
  "assistant location",
  ...roleSteps,
  "local panel before reboot",
  "reboot",
  "assistant location",
  "local panel after reboot",
  "local panel share",
  "local panel selection",
];
const panelCases = {
  "local panel before reboot":
    "offline,stop,retry,threads,cancel,approve,pending,quoted,source",
  "local panel after reboot": "reboot,drafts,history,no_replay,paired,omitted",
  "local panel share": "resolve,reject,discard,leave,confirm,isolated,readonly",
  "local panel selection":
    "resolve,reject,discard,leave,confirm,result,isolated,instruction",
};
const extras = [
  "panel",
  "fixtures",
  "assistRole",
  "phoneUse",
  "manager",
  "selectionMenu",
  "jellySelection",
  "interrupt",
  "profileUsers",
  "wireguard",
];

const object = (v: unknown): v is Json =>
  typeof v === "object" && v !== null && !Array.isArray(v);
const matches = (v: unknown, pattern: RegExp) =>
  typeof v === "string" && pattern.test(v);
const count = (v: unknown): v is number => Number.isSafeInteger(v) && +v! >= 0;

// Null means absent in Settings. Restoring the effective default by writing
// it explicitly would change that stored state.
function validPowerSettings(before: Json, assigned: Json, restored: Json) {
  if (
    !object(before.effective) ||
    !object(before.stored) ||
    !object(assigned.effective) ||
    !object(assigned.stored) ||
    !object(restored.effective) ||
    !object(restored.stored)
  )
    return false;
  for (const [key, target] of [
    ["long", "5"],
    ["chord", "2"],
  ] as const) {
    const active = before.effective[key];
    const stored = before.stored[key];
    if (
      (active !== "1" && active !== target) ||
      (stored !== null && stored !== active) ||
      assigned.effective[key] !== target ||
      assigned.stored[key] !== target ||
      restored.effective[key] !== active ||
      restored.stored[key] !== stored
    )
      return false;
  }
  return assigned.powerMenu === "power + volume up";
}

function read(path: string, name: string) {
  let fd: number | undefined;
  try {
    fd = openSync(
      path,
      constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK,
    );
    const info = fstatSync(fd);
    if (!info.isFile() || info.size > 4 * 1024 * 1024) throw Error();
    return readFileSync(fd, "utf8");
  } catch {
    throw Error(name + ": missing, unreadable, oversized or not a plain file");
  } finally {
    if (fd !== undefined) closeSync(fd);
  }
}

function json(path: string, name: string): unknown {
  const text = read(path, name);
  try {
    return JSON.parse(text);
  } catch {
    throw Error(name + ": invalid JSON");
  }
}

function receiptHashes(path: string, names = images, kind = "image") {
  const result = new Map<string, string>();
  for (const line of read(path, "checksums").replace(/\n$/, "").split("\n")) {
    const row = /^([0-9a-f]{64})  ([A-Za-z0-9.-]+)$/.exec(line);
    if (!row || !names.includes(row[2]) || result.has(row[2]))
      throw Error("checksums: invalid " + kind + " checksum list");
    result.set(row[2], row[1]);
  }
  if (result.size !== names.length)
    throw Error("checksums: incomplete " + kind + " checksum list");
  return result;
}

export function checkEvidence(dir: string, options: Options = {}): Result {
  const failures: string[] = [];
  try {
    return check(dir, options, failures);
  } catch (error) {
    // Only read(), json() and check() throw here, all with fixed messages.
    return {
      ok: false,
      failures: [
        ...failures,
        error instanceof Error ? error.message : "Evidence check failed",
      ],
    };
  }
}

function check(dir: string, options: Options, failures: string[]): Result {
  if (options.stock && (options.integrated || options.checksums))
    throw Error("--integrated and --checksums require a JesusOS run");
  if (options.integrated && !options.checksums)
    throw Error("--integrated requires --checksums");
  const panelFile = options.panelChecksums;
  const pinPanel = panelFile !== undefined;
  if (pinPanel && !options.integrated && !options.stock)
    throw Error("--panel-checksums requires --integrated or --stock");
  const checkPanel = options.integrated || pinPanel;
  const kind = options.stock ? "stock" : "lineage";
  const need = (ok: boolean, message: string) => {
    if (!ok) failures.push(message);
  };
  const receipt = options.checksums
    ? receiptHashes(options.checksums)
    : undefined;

  const summary = json(join(dir, "summary.json"), "summary");
  if (!object(summary) || !object(summary.image))
    throw Error("summary: unexpected format");
  const image = summary.image;
  if (image.kind !== kind)
    throw Error(`summary: expected a ${kind} run (--stock selects controls)`);
  need(
    summary.boots === 2 && summary.passed === 2,
    "summary: expected two requested and two passed cold boots",
  );
  need(summary.error === "", "summary: run reported an error");
  const time = (v: unknown) =>
    matches(v, /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z$/)
      ? Date.parse(String(v))
      : NaN;
  need(
    time(summary.finished) > time(summary.started),
    "summary: missing or invalid start and finish times",
  );
  need(
    typeof summary.snapshot === "boolean",
    "summary: missing snapshot setting",
  );
  need(
    count(summary.timeout) && summary.timeout >= 1 && summary.timeout <= 1800,
    "summary: invalid timeout",
  );
  need(
    summary.restoreSnapshot === undefined ||
      summary.restoreSnapshot === false ||
      (summary.restoreSnapshot === true && summary.snapshot === true),
    "summary: invalid snapshot restore setting",
  );
  if (options.requireRestore)
    need(summary.restoreSnapshot === true, "summary: restore required");
  need(
    summary.provision === undefined ||
      summary.provision === false ||
      (summary.provision === true && kind === "lineage"),
    "summary: invalid provisioning setting",
  );
  need(
    summary.power === undefined ||
      summary.power === false ||
      (summary.power === true && matches(summary.panel, /\S/)),
    "summary: invalid power setting or missing --panel",
  );
  if (options.requireProvision)
    need(summary.provision === true, "summary: provisioning required");
  if (options.requirePower)
    need(summary.power === true, "summary: power required");
  if (summary.linked !== undefined)
    need(matches(summary.linked, /\S/), "summary: invalid linked option");
  const api = /^android-(\d+)(?:\.\d+)*$/.exec(String(image.target))?.[1];
  if (kind === "lineage") {
    need(
      image.target === "android-37" &&
        image.tag === "lineage" &&
        matches(image.fingerprint, /:userdebug\//) &&
        String(image.fingerprint).includes(`/${product}/`),
      "summary: unexpected JesusOS image identity",
    );
    const hashes = object(summary.images) ? summary.images : {};
    need(
      Object.keys(hashes).length === images.length &&
        images.every((name) => matches(hashes[name], /^[0-9a-f]{64}$/)),
      "summary: missing or invalid JesusOS image hashes",
    );
    if (receipt)
      for (const name of images)
        need(
          hashes[name] === receipt.get(name),
          "summary: checksum mismatch for " + name,
        );
  } else {
    need(!!api, "summary: invalid stock image target");
  }
  if (checkPanel)
    need(matches(summary.panel, /\S/), "summary: run did not use --panel");
  const expectedApks = [
    ...(options.stock ? ["JesusAssistant.apk"] : []),
    "PanelTests.apk",
    ...(summary.linked ? ["LinkedTests.apk"] : []),
  ];
  const panelHashes = pinPanel
    ? receiptHashes(panelFile, expectedApks, "panel APK")
    : undefined;

  const ids = new Set<string>();
  const fingerprints = new Set<unknown>();
  const boots: Boot[] = [];
  let provisionPersisted = false;
  for (const cold of [1, 2]) {
    const name = `cold-${cold}`;
    const fail = (ok: boolean, message: string) =>
      need(ok, `${name}: ${message}`);
    if (!lstatSync(join(dir, name), { throwIfNoEntry: false })?.isDirectory())
      throw Error(name + ": missing or not a plain directory");
    const events = json(join(dir, name, "events.json"), name);
    if (
      !Array.isArray(events) ||
      !events.every(
        (e): e is Json =>
          object(e) && typeof e.step === "string" && count(e.elapsedMs),
      )
    )
      throw Error(name + ": unexpected event format");
    fail(
      events.every(
        (e, i) => !i || Number(e.elapsedMs) >= Number(events[i - 1].elapsedMs),
      ),
      "event times go backwards",
    );
    fail(!events.some((e) => e.step === "failed"), "run recorded a failure");
    const found = events.filter((e) => core.includes(String(e.step)));
    const wrong = core.findIndex((step, i) => found[i]?.step !== step);
    if (wrong >= 0 || found.length !== core.length)
      throw Error(
        `${name}: missing, repeated or misplaced step near '${core[wrong] ?? "passed"}'`,
      );
    const [
      launch,
      boot,
      firstIdentity,
      home,
      settings,
      network,
      browser,
      fixture,
      stable,
      reboot,
      secondIdentity,
      after,
      passed,
    ] = found;
    const at = (e: Json) => events.indexOf(e);
    const provisioning = events.filter((e) => e.step === "test provisioning");
    const persisted = events.filter(
      (e) => e.step === "test provisioning persisted",
    );
    if (summary.provision === true) {
      fail(
        provisioning.length === 1 &&
          at(firstIdentity) < at(provisioning[0]) &&
          at(provisioning[0]) < at(home),
        "missing, repeated or misplaced provisioning",
      );
      // Allow the original baseline to predate the post-reboot readback.
      if (cold === 1) provisionPersisted = persisted.length > 0;
      fail(
        options.integrated || provisionPersisted
          ? persisted.length === 1 &&
              at(secondIdentity) < at(persisted[0]) &&
              at(persisted[0]) < at(after)
          : persisted.length === 0,
        "invalid provisioning persistence evidence",
      );
    } else
      fail(
        !provisioning.length && !persisted.length,
        "unexpected provisioning",
      );
    fail(
      events[0] === launch && events.at(-1) === passed,
      "launch or final success is out of place",
    );
    const argv = Array.isArray(launch.argv) ? launch.argv : [];
    fail(
      argv.includes("-wipe-data") && argv.includes("-no-snapshot-load"),
      "launch was not a clean cold boot",
    );

    const limit = Number(summary.timeout) * 1000 + 50;
    for (const e of [boot, reboot]) {
      const step = String(e.step);
      const previous = e === boot ? 0 : Number(events[at(e) - 1].elapsedMs);
      fail(
        matches(e.id, /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i),
        `invalid ${step} ID`,
      );
      const id = String(e.id).toLowerCase();
      fail(!ids.has(id), `reused ${step} ID`);
      ids.add(id);
      fail(
        count(e.durationMs) &&
          e.durationMs > 0 &&
          e.durationMs <= limit &&
          // Both sides are rounded separately by the recorder.
          e.durationMs <= Number(e.elapsedMs) - previous + 2,
        `invalid ${step} duration`,
      );
    }
    for (const [e, phase] of [
      [firstIdentity, "boot"],
      [secondIdentity, "reboot"],
    ] as const) {
      fail(e.selinux === "Enforcing", `SELinux not enforcing after ${phase}`);
      fail(
        matches(e.fingerprint, /\S/) &&
          matches(e.product, /\S/) &&
          e.qemu === "1" &&
          e.abi === "x86_64" &&
          (kind === "lineage"
            ? e.fingerprint === image.fingerprint &&
              e.product === product &&
              e.version === "24.0" &&
              e.type === "userdebug" &&
              e.api === "37"
            : e.version === "" && e.product !== product && e.api === api),
        `target identity mismatch after ${phase}`,
      );
      fingerprints.add(e.fingerprint);
    }

    fail(
      home.pkg === "com.android.launcher3" &&
        after.pkg === "com.android.launcher3",
      "unexpected launcher",
    );
    fail(
      settings.pkg === "com.android.settings",
      "unexpected Settings application",
    );
    fail(
      network.host === "10.0.2.2" && count(network.durationMs),
      "invalid loopback network evidence",
    );
    const browserPkg =
      kind === "lineage" ? "org.lineageos.jelly" : "org.chromium.webview_shell";
    fail(browser.pkg === browserPkg, "unexpected browser");
    fail(
      fixture.requested === true,
      "browser did not request the local fixture",
    );
    fail(matches(stable.pid, /^\d+$/), "invalid system_server evidence");

    const crashBetween = (from: Json, to: Json) =>
      events
        .slice(at(from) + 1, at(to))
        .some((e) => e.step === "crash buffer checked");
    fail(crashBetween(stable, reboot), "missing crash check before reboot");
    fail(crashBetween(after, passed), "missing crash check after reboot");
    const saves = events.filter((e) => e.step === "snapshot");
    const loads = events.filter((e) => e.step === "snapshot restored");
    const resumed = events.filter((e) => e.step === "after-restore");
    if (cold === 2 && summary.snapshot === true) {
      fail(
        saves.length === 1 &&
          saves[0].name === "clean" &&
          at(home) < at(saves[0]) &&
          at(saves[0]) < at(settings),
        "missing or misplaced clean snapshot",
      );
    } else fail(saves.length === 0, "unexpected snapshot");
    const disk = events.filter((e) => e.step === "snapshot disk verified");
    if (cold === 2 && summary.restoreSnapshot === true) {
      const load = loads[0];
      fail(
        saves.length === 1 &&
          loads.length === 1 &&
          resumed.length === 1 &&
          at(saves[0]) < at(load) &&
          at(load) < at(resumed[0]) &&
          at(resumed[0]) < at(settings) &&
          resumed[0].pkg === home.pkg &&
          load.name === "clean" &&
          load.id === boot.id &&
          load.pid === stable.pid &&
          load.marker === "absent" &&
          count(load.durationMs) &&
          load.durationMs > 0 &&
          load.durationMs <=
            Number(load.elapsedMs) - Number(saves[0].elapsedMs) + 2 &&
          crashBetween(resumed[0], settings) &&
          disk.length === 1 &&
          disk[0].marker === "absent" &&
          at(after) < at(disk[0]) &&
          crashBetween(disk[0], passed),
        "invalid snapshot restore evidence",
      );
    } else
      fail(
        !loads.length && !resumed.length && !disk.length,
        "unexpected restore",
      );

    const linked = events.filter((e) => e.step === "Linked requests");
    if (cold === 2 && summary.linked) {
      const call = linked[0];
      const methods = [
        "t3_environment_links",
        "t3_project_list",
        "t3_thread_launch",
        "t3_thread_list",
        "t3_thread_send",
        "t3_thread_send",
        "t3_thread_read",
      ];
      const stages = [
        "links",
        "projects",
        "lost",
        "restore",
        "reconcile",
        "followup_lost",
        "restore_followup",
        "retry",
        "read",
      ];
      fail(
        linked.length === 1 &&
          at(after) < at(call) &&
          crashBetween(call, passed) &&
          call.host === "loopback fixture" &&
          matches(call.localNetwork, /^(implicit|absent)$/) &&
          Array.isArray(call.pids) &&
          call.pids.length === 3 &&
          new Set(call.pids).size === 3 &&
          call.pids.every((pid) => count(pid) && pid > 0 && pid <= 9999999) &&
          call.restored === "UNCERTAIN" &&
          call.followupRestored === "UNCERTAIN" &&
          call.deliveries === 1 &&
          JSON.stringify(call.methods) === JSON.stringify(methods) &&
          JSON.stringify(call.passed) === JSON.stringify(stages),
        "invalid linked recovery",
      );
    } else fail(!linked.length, "unexpected linked recovery");

    const power = events.filter((e) => powerSteps.includes(String(e.step)));
    const shortcuts = events.filter((e) => e.step === "assistant shortcut");
    const expectShortcuts =
      cold === 2 && summary.power === true && kind === "lineage";
    fail(
      shortcuts.length === (expectShortcuts ? 3 : 0),
      "unexpected shortcut count",
    );
    if (cold !== 2 || summary.power !== true)
      fail(!power.length, "unexpected power test");
    if (cold === 2 && (summary.power === true || checkPanel)) {
      const role = events.filter((e) => roleSteps.includes(String(e.step)));
      if (
        role.length !== roleSteps.length ||
        roleSteps.some((step, i) => role[i].step !== step) ||
        at(role[0]) <= at(stable) ||
        at(role[4]) >= at(reboot)
      )
        throw Error(
          name + ": missing, repeated or misplaced panel step during Assist",
        );
      fail(
        role[0].mode === "panel",
        "Assist was not tested with the local panel",
      );
      [
        ["home", "com.android.launcher3"],
        ["settings", "com.android.settings"],
        ["browser", browserPkg],
      ].forEach(([from, pkg], i) => {
        const e = role[1 + i];
        fail(
          e.from === from && e.pkg === pkg && e.returned === true,
          `invalid Assist invocation from ${from}`,
        );
        if (expectShortcuts) {
          const shortcut = shortcuts[i];
          const next = i === 1 ? power[0] : role[i + 2];
          fail(
            shortcut?.keys === "META_LEFT+SPACE" &&
              shortcut.from === from &&
              shortcut.pkg === pkg &&
              shortcut.returned === true &&
              at(e) < at(shortcut) &&
              at(shortcut) < at(next),
            `invalid assistant shortcut from ${from}`,
          );
        }
      });
      if (summary.power === true) {
        const [before, assigned, press, restored] = power;
        fail(
          power.length === powerSteps.length &&
            powerSteps.every((step, i) => power[i].step === step) &&
            at(role[2]) < at(before) &&
            at(restored) < at(role[3]) &&
            press.from === "settings" &&
            press.returned === true &&
            validPowerSettings(before, assigned, restored) &&
            crashBetween(role[4], reboot),
          "invalid power test or restoration",
        );
      }
    }

    if (checkPanel) {
      const installs = events.filter((e) => e.step === "installed APK");
      const source = options.stock ? "stock sideload" : "system image";
      fail(
        !events.some(
          (e) =>
            (e.step === "installed APK" &&
              (!matches(e.name, /^[\w.-]+\.apk$/) ||
                (!options.stock &&
                  matches(e.name, /^JesusAssistant\.apk$/i)))) ||
            (e.step === "assistant location" && e.source !== source),
        ),
        options.stock
          ? "expected stock sideload and identified installs"
          : "assistant was sideloaded or an install is unidentified",
      );
      const panel = events.filter((e) => panelSteps.includes(String(e.step)));
      if (cold === 1)
        fail(
          installs.length === 0 && panel.length === 1 && panel[0] === reboot,
          "unexpected installation or panel step on first boot",
        );
      if (cold === 2) {
        const bad = panelSteps.findIndex((step, i) => panel[i]?.step !== step);
        if (bad >= 0 || panel.length !== panelSteps.length)
          throw Error(
            `${name}: missing, repeated or misplaced panel step near '${panelSteps[bad] ?? "local panel share"}'`,
          );
        fail(
          panel[0].phase === "before" &&
            panel[8].phase === "after" &&
            at(after) < at(panel[8]),
          "assistant package was not checked before and after reboot",
        );
        const tests = installs.filter((e) => e.name === "PanelTests.apk");
        fail(
          tests.length === 1 &&
            matches(tests[0].sha256, /^[0-9a-f]{64}$/) &&
            at(stable) < at(tests[0]) &&
            at(tests[0]) < at(panel[0]),
          "missing, repeated or misplaced PanelTests.apk installation",
        );
        if (panelHashes)
          fail(
            installs.length === expectedApks.length &&
              installs.every(
                (e, i) =>
                  e.name === expectedApks[i] &&
                  e.sha256 === panelHashes.get(expectedApks[i]) &&
                  (e.name === "LinkedTests.apk"
                    ? at(panel.at(-1)!) < at(e) && at(e) < at(linked[0])
                    : at(stable) < at(e) && at(e) < at(panel[0])),
              ),
            "panel APK installation order or checksum mismatch",
          );
        for (const [step, cases] of Object.entries(panelCases)) {
          const e = panel.find((v) => v.step === step)!;
          fail(
            Array.isArray(e.passed) &&
              JSON.stringify(e.passed) === JSON.stringify(cases.split(",")),
            `incomplete ${step} checks`,
          );
        }
        fail(
          crashBetween(panel[6], reboot) && crashBetween(panel.at(-1)!, passed),
          "missing crash check after panel tests",
        );
      }
    }
    boots.push({
      bootMs: Number(boot.durationMs),
      rebootMs: Number(reboot.durationMs),
      totalMs: Number(passed.elapsedMs),
    });
  }
  need(fingerprints.size === 1, "fingerprint changed between boots");
  if (failures.length) return { ok: false, failures };
  return {
    ok: true,
    kind,
    integrated: !!options.integrated,
    receipt: !!receipt,
    ...(panelHashes && { panelReceipt: true as const }),
    snapshot: summary.snapshot === true,
    restored: summary.restoreSnapshot === true,
    linked: !!summary.linked,
    power: summary.power === true,
    provision: summary.provision === true,
    provisionPersisted,
    boots,
    notChecked: extras.filter(
      (name) => summary[name] && !(name === "panel" && checkPanel),
    ),
  };
}

function main() {
  let result: Result;
  try {
    const { values, positionals } = parseArgs({
      args: Bun.argv.slice(2),
      allowPositionals: true,
      options: {
        stock: { type: "boolean", default: false },
        integrated: { type: "boolean", default: false },
        checksums: { type: "string" },
        "panel-checksums": { type: "string" },
        "require-restore": { type: "boolean" },
        "require-power": { type: "boolean" },
        "require-provision": { type: "boolean" },
      },
    });
    if (
      positionals.length !== 1 ||
      !positionals[0] ||
      values.checksums === "" ||
      values["panel-checksums"] === "" ||
      (values["panel-checksums"] && !values.stock && !values.integrated) ||
      (values.integrated && !values.checksums) ||
      (values.stock && (values.integrated || values.checksums))
    )
      throw Error();
    result = checkEvidence(positionals[0], {
      ...values,
      panelChecksums: values["panel-checksums"],
      requireRestore: values["require-restore"],
      requirePower: values["require-power"],
      requireProvision: values["require-provision"],
    });
  } catch {
    console.error(
      "Use acceptance.ts RUN_DIR [--require-restore] [--require-power] [--require-provision] [--stock | --checksums FILE [--integrated]] [--panel-checksums FILE]",
    );
    process.exitCode = 2;
    return;
  }
  console.log(JSON.stringify(result));
  if (!result.ok) process.exitCode = 1;
}
if (import.meta.main) main();
