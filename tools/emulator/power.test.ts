import { expect, test } from "bun:test";
import { testPower } from "./power";

const pkg = "org.jesusos.assistant";
const id = "f1a7c80c-5c38-4200-b3a7-57f600bc32a2";
const source = "com.android.settings/.Settings";
const long = "power_button_long_press";
const chord = "key_chord_power_volume_up";

function guest(lineage = false, initial: Record<string, string> = {}) {
  const state = {
    settings: { ...initial } as Record<string, string>,
    visible: source,
    opens: pkg + "/" + pkg + ".AssistActivity",
    id,
    calls: [] as string[],
    keys: [] as string[],
    writes: [] as string[],
    events: [] as { step: string; [key: string]: unknown }[],
    override: (_: string): string | undefined => undefined,
  };
  const defaults = lineage
    ? { long: "1", chord: "1" }
    : { long: "5", chord: "2" };
  const respond = (cmd: string): string => {
    if (cmd === "getprop")
      return [
        "[ro.boot.qemu]: [1]",
        "[ro.product.device]: [emu64x]",
        "[ro.build.type]: [userdebug]",
        "[ro.build.version.sdk]: [37]",
        `[ro.product.name]: [${lineage ? "lineage_sdk_phone_x86_64" : "sdk_phone64_x86_64"}]`,
        lineage ? "[ro.lineage.build.version]: [24.0]" : "",
      ].join("\r\n");
    if (cmd === "cat /proc/sys/kernel/random/boot_id") return state.id;
    if (cmd === "am get-current-user") return "0";
    if (cmd === "am get-started-user-state 0") return "RUNNING_UNLOCKED";
    if (cmd.startsWith("cmd role get-role-holders")) return pkg;
    if (cmd === "settings --user 0 get secure assistant")
      return pkg + "/.AssistActivity";
    if (cmd === "settings --user 0 get secure user_setup_complete") return "1";
    if (cmd === "settings --user 0 get secure long_press_timeout") return "400";
    if (cmd.startsWith("settings --user 0 --lineage get system torch")) {
      expect(lineage).toBe(true);
      return "null";
    }
    if (cmd.startsWith("settings list global |"))
      return Object.entries({ device_provisioned: "1", ...state.settings })
        .map((row) => row.join("="))
        .join("\n");
    if (cmd.startsWith("dumpsys window policy |"))
      return `    mLongPressOnPowerBehavior=${
        (state.settings[long] ?? defaults.long) === "5"
          ? "LONG_PRESS_POWER_ASSISTANT"
          : "LONG_PRESS_POWER_GLOBAL_ACTIONS"
      }
    mLongPressOnPowerAssistantTimeoutMs=500
    mVeryLongPressOnPowerBehavior=VERY_LONG_PRESS_POWER_NOTHING`;
    if (cmd.startsWith("dumpsys input |"))
      return `  mPowerVolUpBehavior = ${state.settings[chord] ?? defaults.chord}`;
    if (cmd.startsWith("dumpsys window |"))
      return `mCurrentFocus=Window{ade31 u0 ${state.visible}}`;
    const write = cmd.match(
      /^\[ "\$\(cat [^)]+\)" = ([-\da-f]+) \] && settings (put|delete) global (\w+)(?: (\d))?$/,
    );
    if (write) {
      expect(write[1]).toBe(state.id);
      expect([long, chord]).toContain(write[3]!);
      state.writes.push(write.slice(2).filter(Boolean).join(" "));
      if (write[2] === "put") state.settings[write[3]!] = write[4]!;
      else delete state.settings[write[3]!];
      return "";
    }
    if (cmd.includes("input keyevent")) {
      for (const check of [
        `boot_id)" = ${id} ]`,
        '"$(am get-current-user)" = 0 ]',
        `android.app.role.ASSISTANT)" = ${pkg} ]`,
        `secure assistant)" = ${pkg}/.AssistActivity ]`,
        "mWakefulness=Awake",
        `grep -Fq ' u0 ${state.visible}}'`,
      ])
        expect(cmd).toContain(check);
      const key = cmd.match(/input keyevent (.*?)(?: && echo pressed)?$/)![1]!;
      state.keys.push(key);
      if (key === "KEYCODE_BACK") {
        expect(state.visible).toBe(state.opens);
        state.visible = source;
        return "";
      }
      expect(key).toBe("--duration 1000 KEYCODE_POWER");
      expect(cmd).toContain("=LONG_PRESS_POWER_ASSISTANT$'");
      expect(state.settings).toMatchObject({ [long]: "5", [chord]: "2" });
      state.visible = state.opens;
      return "pressed";
    }
    throw Error("Unexpected command: " + cmd);
  };
  return Object.assign(state, {
    respond,
    run: () =>
      testPower(
        async (cmd, ms) => {
          expect(ms).toBeGreaterThan(0);
          state.calls.push(cmd);
          return state.override(cmd) ?? respond(cmd);
        },
        (step, data) => state.events.push({ step, ...data }),
        100,
      ),
  });
}

const power = "--duration 1000 KEYCODE_POWER";

for (const lineage of [false, true])
  for (const initial of [
    {},
    { [long]: "1", [chord]: "1" },
    { [long]: "5", [chord]: "2" },
    { [long]: "1" },
  ] as Record<string, string>[])
    test(`one long press and exact restore on ${lineage ? "Lineage" : "stock"} from ${JSON.stringify(initial)}`, async () => {
      const g = guest(lineage, initial);
      await g.run();
      expect(g.keys).toEqual([power, "KEYCODE_BACK"]);
      expect(g.visible).toBe(source);
      expect(g.settings).toEqual(initial);
      const original = {
        stored: { long: initial[long] ?? null, chord: initial[chord] ?? null },
        effective: {
          long: initial[long] ?? (lineage ? "1" : "5"),
          chord: initial[chord] ?? (lineage ? "1" : "2"),
        },
      };
      expect(g.events).toEqual([
        { step: "power settings before", ...original },
        {
          step: "power long press assigned",
          stored: { long: "5", chord: "2" },
          effective: { long: "5", chord: "2" },
          powerMenu: "power + volume up",
        },
        { step: "power long press", from: "settings", returned: true },
        { step: "power settings restored", ...original },
      ]);
      expect(g.calls.join("\n")).not.toMatch(/emergency|reboot|shutdown|svc /i);
    });

test("write the chord first and restore it last", async () => {
  const g = guest(true);
  await g.run();
  expect(g.writes).toEqual([
    `put ${chord} 2`,
    `put ${long} 5`,
    `delete ${long}`,
    `delete ${chord}`,
  ]);
});

const policy = (behavior: string, very = "NOTHING", timeout = 500) =>
  `mLongPressOnPowerBehavior=${behavior}\nmLongPressOnPowerAssistantTimeoutMs=${timeout}\nmVeryLongPressOnPowerBehavior=VERY_LONG_PRESS_POWER_${very}`;
for (const [name, prefix, value] of [
  ["physical device", "getprop", "[ro.boot.qemu]: [0]"],
  ["invalid boot", "cat /proc/", "unknown"],
  ["other user", "am get-current-user", "10"],
  ["locked user", "am get-started-user-state", "RUNNING_LOCKED"],
  ["setup", "settings --user 0 get secure user_setup", "0"],
  ["other role", "cmd role", "private.other"],
  ["other component", "settings --user 0 get secure assistant", pkg + "/.X"],
  ["timeout", "settings --user 0 get secure long_press", "1000"],
  ["torch", "settings --user 0 --lineage", "1"],
  ["focus", "dumpsys window |", "mCurrentFocus=Window{a u0 private.app/.A}"],
  ["no listing", "settings list", ""],
  ["mismatched setting", "settings list", `device_provisioned=1\n${long}=5`],
  ["duplicates", "settings list", `device_provisioned=1\n${long}=1\n${long}=5`],
  ["shutdown", "dumpsys window policy", policy("LONG_PRESS_POWER_SHUT_OFF")],
  [
    "very long press",
    "dumpsys window policy",
    policy("LONG_PRESS_POWER_ASSISTANT", "GLOBAL_ACTIONS"),
  ],
  [
    "short timeout",
    "dumpsys window policy",
    policy("LONG_PRESS_POWER_ASSISTANT", "NOTHING", 250),
  ],
  ["chord", "dumpsys input", "mPowerVolUpBehavior = 0"],
] as const)
  test(`refuse before any change: ${name}`, async () => {
    const g = guest(true);
    g.override = (cmd) => (cmd.startsWith(prefix) ? value : undefined);
    const error = await g.run().then(
      () => undefined,
      (e) => e,
    );
    expect(error).toBeInstanceOf(Error);
    expect(error.message).not.toContain("private.");
    expect(error.message).not.toContain("Unexpected command");
    expect(g.writes).toEqual([]);
    expect(g.keys).toEqual([]);
  });

test("refuse a factory shutdown long press", async () => {
  const g = guest();
  g.override = (cmd) =>
    cmd === "getprop"
      ? g.respond(cmd) + "\n[factory.long_press_power_off]: [1]"
      : undefined;
  await expect(g.run()).rejects.toThrow("shuts down");
  expect(g.writes).toEqual([]);
});

test("restore after a lost write acknowledgement, without a key", async () => {
  const g = guest(true, { [chord]: "1" });
  g.override = (cmd) => {
    if (cmd.endsWith(`put global ${long} 5`)) {
      g.respond(cmd);
      throw Error("lost write");
    }
    return undefined;
  };
  await expect(g.run()).rejects.toThrow("lost write");
  expect(g.settings).toEqual({ [chord]: "1" });
  expect(g.keys).toEqual([]);
});

test("never press if system_server ignores the setting", async () => {
  const g = guest(true);
  g.override = (cmd) =>
    cmd.startsWith("dumpsys window policy |")
      ? policy("LONG_PRESS_POWER_GLOBAL_ACTIONS")
      : undefined;
  await expect(g.run()).rejects.toThrow("Power timeout: power settings");
  expect(g.settings).toEqual({});
  expect(g.keys).toEqual([]);
});

for (const reached of [false, true])
  test(`never retry a ${reached ? "lost" : "denied"} power press`, async () => {
    const g = guest(true);
    let presses = 0;
    g.override = (cmd) => {
      if (!cmd.includes("KEYCODE_POWER")) return undefined;
      presses++;
      if (reached) g.respond(cmd);
      throw Error("press failed");
    };
    await expect(g.run()).rejects.toThrow("press failed");
    expect(presses).toBe(1);
    expect(g.keys).toEqual(reached ? [power] : []);
    expect(g.settings).toEqual({});
  });

test("never send Back to an unexpected window", async () => {
  const g = guest(true);
  g.opens = pkg + "/.DiagnosticActivity";
  await expect(g.run()).rejects.toThrow("assistant focus");
  expect(g.keys).toEqual([power]);
  expect(g.settings).toEqual({});
});

test("report a wrong return window and still restore", async () => {
  const g = guest(true);
  g.override = (cmd) => {
    if (!cmd.includes("KEYCODE_BACK")) return undefined;
    g.respond(cmd);
    g.visible = "com.android.launcher3/.Launcher";
    return "";
  };
  await expect(g.run()).rejects.toThrow("return to Settings");
  expect(g.settings).toEqual({});
});

test("retry a failed restore", async () => {
  const g = guest(true);
  let failures = 1;
  g.override = (cmd) => {
    if (cmd.includes(`delete global ${long}`) && failures-- > 0)
      throw Error("transient");
    return undefined;
  };
  await g.run();
  expect(g.settings).toEqual({});
});

test("leave values changed by others and still restore the rest", async () => {
  const g = guest(true);
  g.override = (cmd) => {
    if (!cmd.includes("KEYCODE_BACK")) return undefined;
    g.settings[long] = "0";
    return g.respond(cmd);
  };
  await expect(g.run()).rejects.toThrow("changed during test");
  expect(g.settings).toEqual({ [long]: "0" });
});

test("never write to a replacement guest and report both errors", async () => {
  const g = guest(true);
  g.override = (cmd) => {
    if (!cmd.includes("KEYCODE_POWER")) return undefined;
    g.id = "00000000-0000-0000-0000-000000000000";
    throw Error("press failed");
  };
  const error = await g.run().catch((e) => e);
  expect(error).toBeInstanceOf(AggregateError);
  expect(error.errors.map((e: Error) => e.message)).toEqual([
    "press failed",
    "Guest changed before power cleanup",
  ]);
  expect(g.writes).toHaveLength(2);
  expect(g.events.map((e) => e.step)).not.toContain("power settings restored");
});
