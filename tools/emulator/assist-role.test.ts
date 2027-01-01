import { expect, test } from "bun:test";
import { testAssistRole } from "./assist-role";

const pkg = "org.jesusos.assistant.fixture";
const role = "--user 0 android.app.role.ASSISTANT";
const add = `cmd role add-role-holder ${role} ${pkg}`;
const remove = `cmd role remove-role-holder ${role} ${pkg}`;
const id = "f1a7c80c-5c38-4200-b3a7-57f600bc32a2";

function guest(lineage = false, panel = false) {
  const pkg = panel ? "org.jesusos.assistant" : "org.jesusos.assistant.fixture";
  const add = `cmd role add-role-holder ${role} ${pkg}`;
  const remove = `cmd role remove-role-holder ${role} ${pkg}`;
  const state = {
    holder: "",
    assigned: false,
    panel: ".AssistActivity",
    source: "",
    visible: "",
    powerSettings: {} as Record<string, string>,
    events: [] as {
      step: string;
      from?: string;
      pkg?: string;
      returned?: boolean;
      keys?: string;
    }[],
    calls: [] as string[],
    keys: [] as string[],
    override: (_: string): string | undefined => undefined,
  };
  const command = async (args: string[], ms?: number) => {
    expect(args).toHaveLength(2);
    expect(args[0]).toBe("shell");
    expect(ms).toBeGreaterThan(0);
    const cmd = args[1]!;
    state.calls.push(cmd);
    const response = state.override(cmd);
    if (response !== undefined) return response;
    if (cmd === "getprop")
      return [
        "[ro.boot.qemu]: [1]",
        "[ro.product.device]: [emu64x]",
        "[ro.product.cpu.abi]: [x86_64]",
        "[ro.build.type]: [userdebug]",
        "[ro.build.version.sdk]: [37]",
        lineage
          ? "[ro.product.name]: [lineage_sdk_phone_x86_64]"
          : "[ro.product.name]: [sdk_phone64_x86_64]",
        lineage ? "[ro.lineage.build.version]: [24.0]" : "",
      ].join("\n");
    if (cmd === "cat /proc/sys/kernel/random/boot_id") return id;
    if (cmd === "getenforce") return "Enforcing";
    if (cmd === "am get-current-user") return "0";
    if (cmd === "am get-started-user-state 0") return "RUNNING_UNLOCKED";
    if (
      cmd === "settings get global device_provisioned" ||
      cmd === "settings --user 0 get secure user_setup_complete"
    )
      return "1";
    if (cmd.startsWith("dumpsys role |"))
      return "user_id=0\n        name=android.app.role.ASSISTANT";
    if (cmd.startsWith("dumpsys package " + pkg + " |"))
      return !panel
        ? "flags=[ HAS_CODE TEST_ONLY ]"
        : lineage
          ? "flags=[ SYSTEM HAS_CODE ]"
          : "flags=[ HAS_CODE ]";
    if (cmd.startsWith("cmd package resolve-activity"))
      return "priority=0\n" + pkg + "/.AssistActivity";
    if (cmd === "cmd role get-role-holders " + role) return state.holder;
    if (cmd === "settings --user 0 get secure assistant")
      return state.holder ? pkg + "/.AssistActivity" : "";
    if (cmd === "settings --user 0 get secure voice_interaction_service")
      return "null";
    if (cmd === "settings --user 0 get secure long_press_timeout") return "400";
    if (cmd.startsWith("settings --user 0 --lineage get system torch"))
      return "null";
    if (cmd.startsWith("settings list global |"))
      return Object.entries({ device_provisioned: "1", ...state.powerSettings })
        .map((pair) => pair.join("="))
        .join("\n");
    if (cmd.startsWith("dumpsys window policy |")) {
      const long = state.powerSettings.power_button_long_press ?? "1";
      return [
        "mLongPressOnPowerBehavior=LONG_PRESS_POWER_" +
          (long === "5" ? "ASSISTANT" : "GLOBAL_ACTIONS"),
        "mVeryLongPressOnPowerBehavior=VERY_LONG_PRESS_POWER_NOTHING",
        "mLongPressOnPowerAssistantTimeoutMs=500",
      ].join("\n");
    }
    if (cmd.startsWith("dumpsys input |"))
      return (
        "mPowerVolUpBehavior = " +
        (state.powerSettings.key_chord_power_volume_up ?? "1")
      );
    const write = cmd.match(
      / && settings (put|delete) global (power_button_long_press|key_chord_power_volume_up)(?: (5|2))?$/,
    );
    if (write) {
      expect(cmd).toContain(`boot_id)" = ${id} ]`);
      expect(state.holder).toBe(pkg);
      if (write[1] === "put") state.powerSettings[write[2]!] = write[3]!;
      else delete state.powerSettings[write[2]!];
      return "";
    }
    if (cmd === add || cmd === remove) {
      expect(state.holder).toBe(cmd === add ? "" : pkg);
      state.holder = cmd === add ? pkg : "";
      state.assigned = true;
      return "";
    }
    if (cmd.startsWith("am start -W --user 0 -p ")) {
      expect(state.holder).toBe(pkg);
      state.source = cmd.split(" ")[6] + "/.Source";
      state.visible = state.source;
      if (cmd.includes("BROWSABLE")) {
        const endpoint = cmd.match(
          / -d http:\/\/10\.0\.2\.2:(\d+\/[-\da-f]+)$/,
        )?.[1];
        if (!endpoint) throw Error("Expected an emulator-only page");
        const page = await fetch("http://127.0.0.1:" + endpoint);
        expect(await page.text()).toBe("<!doctype html><title></title>");
      }
      return "Status: ok\nComplete";
    }
    if (cmd.startsWith("dumpsys window |"))
      return `mCurrentFocus=Window{ade31 u0 ${state.visible}}`;
    if (cmd.includes("input key")) {
      expect(cmd).toContain(`boot_id)" = ${id} ]`);
      expect(cmd).toContain("$(am get-current-user)");
      expect(cmd).toContain("$(cmd role get-role-holders " + role + ")");
      if (cmd.includes("KEYCODE_POWER")) {
        expect(cmd).toContain("input keyevent --duration 1000 KEYCODE_POWER");
        expect(cmd).toContain("mWakefulness=Awake");
        expect(state.holder).toBe("org.jesusos.assistant");
        expect(state.visible).toBe("com.android.settings/.Source");
        expect(state.powerSettings).toEqual({
          power_button_long_press: "5",
          key_chord_power_volume_up: "2",
        });
        state.keys.push("KEYCODE_POWER");
        state.visible = pkg + "/" + state.panel;
        return "pressed";
      }
      expect(cmd).toContain(
        `[ "$(settings --user 0 get secure assistant)" = ${pkg}/.AssistActivity ]`,
      );
      if (cmd.includes("keycombination")) {
        expect(
          cmd.endsWith(
            `grep -Fq ' u0 ${state.source}}' && input keyboard keycombination KEYCODE_META_LEFT KEYCODE_SPACE`,
          ),
        ).toBe(true);
        expect(state.visible).toBe(state.source);
        state.keys.push("META_LEFT+SPACE");
        state.visible = pkg + "/" + state.panel;
        return "";
      }
      expect(cmd).toContain(
        `grep -Fq ' u0 ${state.visible}}' && input keyevent`,
      );
      const key = cmd.split(" ").at(-1)!;
      expect(key).toBe(
        state.visible === state.source ? "KEYCODE_ASSIST" : "KEYCODE_BACK",
      );
      state.keys.push(key);
      state.visible =
        key === "KEYCODE_ASSIST" ? pkg + "/" + state.panel : state.source;
      return "";
    }
    throw Error("Unexpected command: " + cmd);
  };
  return Object.assign(state, {
    run: (power = false) =>
      testAssistRole(
        command,
        (step, data) => state.events.push({ step, ...data }),
        panel ? "panel" : "fixture",
        power,
      ),
  });
}

test("panel power invocation restores settings before browser and role cleanup", async () => {
  const g = guest(true, true);
  await g.run(true);
  expect(g.holder).toBe("");
  expect(g.powerSettings).toEqual({});
  const both = [
    "KEYCODE_ASSIST",
    "KEYCODE_BACK",
    "META_LEFT+SPACE",
    "KEYCODE_BACK",
  ];
  expect(g.keys).toEqual([
    ...both,
    ...both,
    "KEYCODE_POWER",
    "KEYCODE_BACK",
    ...both,
  ]);
  expect(g.events.filter((e) => e.step === "assistant shortcut")).toEqual(
    [
      { from: "home", pkg: "com.android.launcher3" },
      { from: "settings", pkg: "com.android.settings" },
      { from: "browser", pkg: "org.lineageos.jelly" },
    ].map((source) => ({
      step: "assistant shortcut",
      ...source,
      returned: true,
      keys: "META_LEFT+SPACE",
    })),
  );
  expect(g.events.map((e) => e.from ?? e.step)).toEqual([
    "assistant role active",
    "home",
    "home",
    "settings",
    "settings",
    "power settings before",
    "power long press assigned",
    "settings",
    "power settings restored",
    "browser",
    "browser",
    "assistant role restored",
  ]);
}, 15_000);

test("assistant shortcut stays out of stock power runs", async () => {
  const g = guest(false, true);
  await g.run(true);
  expect(g.keys).toEqual([
    "KEYCODE_ASSIST",
    "KEYCODE_BACK",
    "KEYCODE_ASSIST",
    "KEYCODE_BACK",
    "KEYCODE_POWER",
    "KEYCODE_BACK",
    "KEYCODE_ASSIST",
    "KEYCODE_BACK",
  ]);
  expect(g.events.some((e) => e.step === "assistant shortcut")).toBe(false);
  expect(g.holder).toBe("");
}, 15_000);

test("a failed shortcut guard is not recorded and still restores the role", async () => {
  const g = guest(true, true);
  const refused = Error("guard refused");
  g.override = (cmd) => {
    if (cmd.includes("keycombination")) throw refused;
    return undefined;
  };
  expect(await g.run(true).catch((e) => e)).toBe(refused);
  expect(g.keys).toEqual(["KEYCODE_ASSIST", "KEYCODE_BACK"]);
  expect(g.events.map((e) => e.step)).toEqual([
    "assistant role active",
    "assist key",
    "assistant role restored",
  ]);
  expect(g.holder).toBe("");
});

test("an ignored shortcut times out without sending Back and restores the role", async () => {
  const g = guest(true, true);
  g.override = (cmd) => (cmd.includes("keycombination") ? "" : undefined);
  await expect(g.run(true)).rejects.toThrow(
    "Assist timeout: focus on org.jesusos.assistant",
  );
  expect(g.keys).toEqual(["KEYCODE_ASSIST", "KEYCODE_BACK"]);
  expect(g.calls.filter((cmd) => cmd.includes("keycombination"))).toHaveLength(
    1,
  );
  expect(g.events.some((e) => e.step === "assistant shortcut")).toBe(false);
  expect(g.holder).toBe("");
  expect(g.events.at(-1)?.step).toBe("assistant role restored");
}, 15_000);

test("never send Back when the shortcut opens another activity", async () => {
  const g = guest(true, true);
  g.override = (cmd) => {
    if (cmd.includes("keycombination")) g.panel = ".DiagnosticActivity";
    return undefined;
  };
  await expect(g.run(true)).rejects.toThrow("Unexpected assist activity");
  expect(g.keys).toEqual(["KEYCODE_ASSIST", "KEYCODE_BACK", "META_LEFT+SPACE"]);
  expect(g.events.some((e) => e.step === "assistant shortcut")).toBe(false);
  expect(g.holder).toBe("");
});

for (const cleanupFails of [false, true]) {
  test(`preserve failed power invocation when role removal ${cleanupFails ? "fails" : "succeeds"}`, async () => {
    const g = guest(true, true);
    const press = Error("lost power acknowledgement");
    const cleanup = Error("role removal failed");
    g.override = (cmd) => {
      if (cmd.includes("KEYCODE_POWER")) throw press;
      if (cleanupFails && cmd.startsWith("cmd role remove-role-holder"))
        throw cleanup;
      return undefined;
    };
    const error = await g.run(true).catch((e) => e);
    expect(g.calls.filter((cmd) => cmd.includes("KEYCODE_POWER"))).toHaveLength(
      1,
    );
    expect(g.powerSettings).toEqual({});
    expect(g.calls.some((cmd) => cmd.includes("BROWSABLE"))).toBe(false);
    if (cleanupFails) {
      expect(error).toBeInstanceOf(AggregateError);
      expect(error.errors[0]).toBe(press);
      expect(error.errors[1]).toBe(cleanup);
      expect(g.events.at(-1)?.step).toBe("power settings restored");
    } else {
      expect(error).toBe(press);
      expect(g.holder).toBe("");
      expect(g.events.at(-1)?.step).toBe("assistant role restored");
    }
  }, 15_000);
}

for (const lineage of [false, true]) {
  test(`distinguish sideloaded and built-in panel on ${lineage ? "JesusOS" : "stock"}`, async () => {
    const ok = guest(lineage, true);
    await ok.run();
    expect(ok.holder).toBe("");
    expect(ok.keys).toHaveLength(6);
    const other = guest(lineage, true);
    other.override = (cmd) =>
      cmd.startsWith("dumpsys package")
        ? lineage
          ? "flags=[ HAS_CODE ]"
          : "flags=[ SYSTEM HAS_CODE ]"
        : undefined;
    await expect(other.run()).rejects.toThrow("flags");
    expect(other.keys).toHaveLength(0);
  });
  test(`system assist and Back from three approved ${lineage ? "JesusOS" : "stock"} activities`, async () => {
    const g = guest(lineage);
    await g.run();
    expect(g.keys).toEqual(
      Array(3).fill(["KEYCODE_ASSIST", "KEYCODE_BACK"]).flat(),
    );
    expect(
      g.events.filter((e) => e.step === "assist key").map((e) => e.pkg),
    ).toEqual([
      "com.android.launcher3",
      "com.android.settings",
      lineage ? "org.lineageos.jelly" : "org.chromium.webview_shell",
    ]);
    expect(g.events.at(-1)?.step).toBe("assistant role restored");
    expect(g.holder).toBe("");
  });
}

test("reject unsafe guests, missing support, unqualified fixtures and existing holders before mutation", async () => {
  for (const [prefix, value] of [
    ["getprop", "[ro.boot.qemu]: [0]"],
    ["getenforce", "Permissive"],
    ["am get-current-user", "10"],
    ["am get-started-user-state", "RUNNING_LOCKED"],
    ["settings get global", "0"],
    ["settings --user 0 get secure user_setup", "0"],
    ["dumpsys role", "user_id=0"],
    ["dumpsys package", "flags=[ HAS_CODE ]"],
    ["cmd package resolve-activity", pkg + "/.Other"],
    ["cmd role get-role-holders", "private.other"],
    ["settings --user 0 get secure assistant", "private.other/.Assistant"],
  ] as const) {
    const g = guest();
    g.override = (cmd) => (cmd.startsWith(prefix) ? value : undefined);
    await expect(g.run()).rejects.toThrow(/Assist|assist/);
    expect(g.calls).not.toContain(add);
    expect(g.calls).not.toContain(remove);
    expect(g.keys).toHaveLength(0);
  }
});

test("a lost assignment acknowledgement still removes only the fixture", async () => {
  const g = guest();
  g.override = (cmd) => {
    if (cmd === add) {
      g.holder = pkg;
      throw Error("assignment timeout");
    }
    return undefined;
  };
  await expect(g.run()).rejects.toThrow("assignment timeout");
  expect(g.calls).toContain(remove);
  expect(g.holder).toBe("");
});

test("never send Back to another activity, even in the same package", async () => {
  const g = guest();
  g.panel = ".DiagnosticActivity";
  await expect(g.run()).rejects.toThrow("Unexpected assist activity");
  expect(g.keys).toEqual(["KEYCODE_ASSIST"]);
  expect(g.holder).toBe("");
});

test("never remove an unrelated holder or touch a replacement guest", async () => {
  for (const changedGuest of [false, true]) {
    const g = guest();
    g.override = (cmd) => {
      if (cmd.startsWith("am start")) {
        if (!changedGuest) g.holder = "private.other";
        return "Status: timeout";
      }
      if (changedGuest && g.assigned && cmd.startsWith("cat /proc/"))
        return "different";
      return undefined;
    };
    await expect(g.run()).rejects.toThrow("changed");
    expect(g.calls).not.toContain(remove);
    expect(JSON.stringify(g.events)).not.toContain("private.other");
  }
});
