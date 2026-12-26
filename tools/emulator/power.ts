const assistant = "org.jesusos.assistant";
const component = assistant + "/.AssistActivity";
const holders = "cmd role get-role-holders --user 0 android.app.role.ASSISTANT";
const setting = "settings --user 0 get secure assistant";
const focus = "dumpsys window | grep -m 1 mCurrentFocus";
const boot = "cat /proc/sys/kernel/random/boot_id";
const longPress = "power_button_long_press";
const chord = "key_chord_power_volume_up";
// device_provisioned proves that a listing without the other keys is complete.
const list = `settings list global | grep -E '^(device_provisioned|${longPress}|${chord})='`;
const policy =
  "dumpsys window policy | grep -E '^[[:space:]]*m(Very)?LongPressOnPower(Behavior|AssistantTimeoutMs)='";
const chordPolicy =
  "dumpsys input | grep -E '^[[:space:]]*mPowerVolUpBehavior = '";
const awake = "dumpsys power | grep -q '^ *mWakefulness=Awake$'";
const actions: Record<string, string> = {
  LONG_PRESS_POWER_GLOBAL_ACTIONS: "1",
  LONG_PRESS_POWER_ASSISTANT: "5",
};

type Values = { long?: string; chord?: string };

// Null distinguishes an absent setting from a value explicitly set to the default.
function evidence(stored: Values, effective: Values) {
  return {
    stored: { long: stored.long ?? null, chord: stored.chord ?? null },
    effective: { long: effective.long, chord: effective.chord },
  };
}

/**
 * One long power press, from Settings, with org.jesusos.assistant already
 * holding the assistant role. Only for the runner's owned, disposable emulator.
 *
 * Uses the values written by Settings' PowerMenuSettingsUtils: long press opens
 * the assistant (5) and power + volume up opens the power menu (2). Neither the
 * power menu nor any emergency or multi-press gesture is triggered.
 */
export async function testPower(
  run: (line: string, ms?: number) => Promise<string>,
  record: (step: string, data?: object) => void,
  waitMs = 10_000,
) {
  const shell = async (line: string, ms = 5000) =>
    (await run(line, ms)).replaceAll("\r", "").trim();

  async function until<T>(reason: string, check: () => Promise<T | false>) {
    const deadline = performance.now() + waitMs;
    do {
      const result = await check();
      if (result !== false) return result;
      await Bun.sleep(Math.min(250, waitMs / 10));
    } while (performance.now() < deadline);
    throw Error("Power timeout: " + reason);
  }

  async function stored(): Promise<Values> {
    const rows = (await shell(list)).split("\n");
    const get = (key: string) => {
      const found = rows.filter((row) => row.startsWith(key + "="));
      if (found.length > 1) throw Error("Ambiguous power settings");
      return found[0]?.slice(key.length + 1);
    };
    if (get("device_provisioned") !== "1")
      throw Error("Power settings unavailable");
    return { long: get(longPress), chord: get(chord) };
  }

  // The values system_server uses, including defaults for unset settings.
  async function effective() {
    const text = await shell(policy);
    const get = (key: string) =>
      text.match(new RegExp(`^\\s*${key}=(\\w+)$`, "m"))?.[1] ?? "";
    return {
      long: actions[get("mLongPressOnPowerBehavior")],
      veryLong: get("mVeryLongPressOnPowerBehavior"),
      timeout: get("mLongPressOnPowerAssistantTimeoutMs"),
      chord: (await shell(chordPolicy)).match(
        /^mPowerVolUpBehavior = (\d+)$/,
      )?.[1],
    };
  }

  async function focused() {
    return (
      (await shell(focus + " || true")).match(
        /mCurrentFocus=Window\{[^}]*\bu0 ([\w.]+\/[\w.$]+)\}/,
      )?.[1] ?? ""
    );
  }
  const isPanel = (window: string) =>
    window === component ||
    window === `${assistant}/${assistant}.AssistActivity`;
  async function waitFocus(
    reason: string,
    accept: (window: string) => boolean,
  ) {
    let previous = "";
    await until(reason, async () => {
      const current = await focused();
      const stable = current === previous && accept(current);
      previous = current;
      return stable;
    });
    return previous;
  }

  const props = (await shell("getprop")).split("\n");
  const has = (key: string, value: string) =>
    props.includes(`[${key}]: [${value}]`);
  const lineage = has("ro.product.name", "lineage_sdk_phone_x86_64");
  const id = await shell(boot);
  if (
    !/^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/.test(id) ||
    !has("ro.boot.qemu", "1") ||
    !has("ro.product.device", "emu64x") ||
    !has("ro.build.type", "userdebug") ||
    !has("ro.build.version.sdk", "37") ||
    (lineage
      ? !has("ro.lineage.build.version", "24.0")
      : !has("ro.product.name", "sdk_phone64_x86_64"))
  )
    throw Error("Power requires an Android 17 phone emulator");
  // This property makes any long press shut down without confirmation.
  const factory = "factory.long_press_power_off";
  if (
    props.some((row) => row.startsWith(`[${factory}]:`)) &&
    !has(factory, "0") &&
    !has(factory, "")
  )
    throw Error("Refusing power key: long press shuts down");
  if (
    (await shell("am get-current-user")) !== "0" ||
    (await shell("am get-started-user-state 0")) !== "RUNNING_UNLOCKED" ||
    (await shell("settings --user 0 get secure user_setup_complete")) !== "1"
  )
    throw Error("Power requires provisioned and unlocked user 0");
  if (
    (await shell(holders)) !== assistant ||
    (await shell(setting)) !== component
  )
    throw Error("Power requires the temporary assistant role");
  // input injects FLAG_LONG_PRESS at this timeout. It must precede the 500 ms
  // power timeout, otherwise a single hold could complete the gesture twice.
  if (
    !["400", "null"].includes(
      await shell("settings --user 0 get secure long_press_timeout"),
    )
  )
    throw Error("Unexpected long press timeout");
  if (
    lineage &&
    !["0", "null"].includes(
      await shell(
        "settings --user 0 --lineage get system torch_long_press_power_gesture",
      ),
    )
  )
    throw Error("Power key is assigned to the torch");

  const source = await waitFocus("Settings focus", (window) =>
    window.startsWith("com.android.settings/"),
  );
  const original = await stored();
  const before = await effective();
  if (
    !before.long ||
    !["1", "2"].includes(before.chord ?? "") ||
    before.veryLong !== "VERY_LONG_PRESS_POWER_NOTHING" ||
    before.timeout !== "500" ||
    (original.long !== undefined && original.long !== before.long) ||
    (original.chord !== undefined && original.chord !== before.chord)
  )
    throw Error("Unknown power button state");
  record("power settings before", evidence(original, before));

  // The settings provider and system_server update asynchronously. Record the
  // same observed pair that passed verification, including on restoration.
  function confirm(reason: string, wanted: Values, policy: Values) {
    return until(reason, async () => {
      const values = await stored();
      const active = await effective();
      return (
        values.long === wanted.long &&
        values.chord === wanted.chord &&
        active.long === policy.long &&
        active.chord === policy.chord &&
        active.veryLong === before.veryLong &&
        active.timeout === before.timeout &&
        evidence(values, active)
      );
    });
  }

  // Recheck everything on the guest immediately before each key.
  const guard = (target: string) =>
    `[ "$(${boot})" = ${id} ] && [ "$(am get-current-user)" = 0 ] && ` +
    `[ "$(${holders})" = ${assistant} ] && [ "$(${setting})" = ${component} ] && ` +
    `${awake} && ${focus} | grep -Fq ' u0 ${target}}'`;
  const put = (key: string, value?: string) =>
    shell(
      `[ "$(${boot})" = ${id} ] && settings ` +
        (value === undefined
          ? `delete global ${key}`
          : `put global ${key} ${value}`),
    );

  async function restore() {
    let failure: unknown;
    for (let attempt = 0; attempt < 3; attempt++) {
      failure = undefined;
      try {
        if ((await shell(boot)) !== id)
          throw Error("Guest changed before power cleanup");
        const now = await stored();
        let foreign = false;
        // Restore long press first so the power menu always stays reachable.
        for (const [name, key, ours] of [
          ["long", longPress, "5"],
          ["chord", chord, "2"],
        ] as const) {
          if (now[name] === original[name]) continue;
          if (now[name] === ours) await put(key, original[name]);
          else foreign = true;
        }
        if (foreign) throw Error("Power settings changed during test");
        return await confirm("power settings cleanup", original, before);
      } catch (error) {
        failure = error;
      }
    }
    throw failure;
  }

  let failed = false;
  let failure: unknown;
  try {
    // Set the chord first so the power menu always stays reachable.
    if (original.chord !== "2") await put(chord, "2");
    if (original.long !== "5") await put(longPress, "5");
    const assigned = { long: "5", chord: "2" };
    record("power long press assigned", {
      powerMenu: "power + volume up",
      ...(await confirm("power settings", assigned, assigned)),
    });

    // Never retried: a second press could count towards a multi-press gesture.
    // One second is past the 500 ms long press, well short of a very long press.
    const pressed = await shell(
      guard(source) +
        " && dumpsys window policy | grep -q '^ *mLongPressOnPowerBehavior=LONG_PRESS_POWER_ASSISTANT$'" +
        " && input keyevent --duration 1000 KEYCODE_POWER && echo pressed",
      20_000,
    );
    if (pressed !== "pressed") throw Error("Power press not confirmed");
    const panel = await waitFocus("assistant focus", isPanel);
    await shell(guard(panel) + " && input keyevent KEYCODE_BACK", 15_000);
    await waitFocus("return to Settings", (window) => window === source);
    record("power long press", { from: "settings", returned: true });
  } catch (error) {
    failed = true;
    failure = error;
  }
  try {
    record("power settings restored", await restore());
  } catch (error) {
    if (!failed) throw error;
    throw new AggregateError(
      [failure, error],
      `Power test and cleanup failed: ${failure}; ${error}`,
    );
  }
  if (failed) throw failure;
}
