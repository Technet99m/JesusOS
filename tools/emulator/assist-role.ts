const role = "--user 0 android.app.role.ASSISTANT";
const holders = "cmd role get-role-holders " + role;
const setting = "settings --user 0 get secure assistant";
const focus = "dumpsys window | grep -m 1 mCurrentFocus";
const boot = "cat /proc/sys/kernel/random/boot_id";

async function until(reason: string, check: () => Promise<boolean>) {
  const deadline = performance.now() + 10_000;
  do {
    if (await check()) return;
    await Bun.sleep(250);
  } while (performance.now() < deadline);
  throw Error("Assist timeout: " + reason);
}

// Only on the smoke runner's owned, freshly wiped emulator, before any other apps.
export async function testAssistRole(
  command: (args: string[], ms?: number) => Promise<string>,
  record: (step: string, data?: object) => void,
  mode: "fixture" | "panel" = "fixture",
  power = false,
) {
  const assistant =
    mode === "panel"
      ? "org.jesusos.assistant"
      : "org.jesusos.assistant.fixture";
  const component = assistant + "/.AssistActivity";
  const shell = async (line: string, ms = 5000) =>
    (await command(["shell", line], ms)).trim().replaceAll("\r", "");
  const props = (await shell("getprop")).split("\n");
  const has = (key: string, value: string) =>
    props.includes(`[${key}]: [${value}]`);
  const lineage = has("ro.product.name", "lineage_sdk_phone_x86_64");
  const id = await shell(boot);
  if (
    !/^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/.test(id) ||
    !has("ro.boot.qemu", "1") ||
    !has("ro.product.device", "emu64x") ||
    !has("ro.product.cpu.abi", "x86_64") ||
    !has("ro.build.type", "userdebug") ||
    !has("ro.build.version.sdk", "37") ||
    (lineage
      ? !has("ro.lineage.build.version", "24.0")
      : !has("ro.product.name", "sdk_phone64_x86_64")) ||
    (await shell("getenforce")) !== "Enforcing"
  )
    throw Error("Assist requires an enforcing Android 17 phone emulator");

  if (
    (await shell("am get-current-user")) !== "0" ||
    (await shell("am get-started-user-state 0")) !== "RUNNING_UNLOCKED" ||
    (await shell("settings get global device_provisioned")) !== "1" ||
    (await shell("settings --user 0 get secure user_setup_complete")) !== "1"
  )
    throw Error("Assist requires provisioned and unlocked user 0");

  // get-role-holders alone also returns empty for an unavailable role.
  const roles = await shell(
    "dumpsys role | grep -E '^[[:space:]]*(user_id=[0-9]+|name=android[.]app[.]role[.]ASSISTANT)$' || true",
  );
  if (!/^user_id=0\s+name=android\.app\.role\.ASSISTANT$/.test(roles))
    throw Error("Assistant role unavailable or additional users present");
  const flags = await shell(
    `dumpsys package ${assistant} | grep -E -m 1 '^[[:space:]]*flags=\\[' || true`,
  );
  const resolved = await shell(
    `cmd package resolve-activity --brief --user 0 -a android.intent.action.ASSIST -p ${assistant}`,
  );
  const isTest = /^flags=\[[^\]]*\bTEST_ONLY\b/.test(flags);
  const isSystem = /^flags=\[[^\]]*\bSYSTEM\b/.test(flags);
  if (
    !flags.startsWith("flags=[") ||
    isTest !== (mode === "fixture") ||
    isSystem !== (mode === "panel" && lineage)
  )
    throw Error("Unexpected assistant package flags");
  if (resolved.split("\n").at(-1) !== component)
    throw Error("Unexpected assist activity");

  const empty = async () =>
    !(await shell(holders)) && ["", "null"].includes(await shell(setting));
  if (
    !(await empty()) ||
    !["", "null"].includes(
      await shell("settings --user 0 get secure voice_interaction_service"),
    )
  )
    throw Error("Refusing to replace an existing assistant");

  async function waitFocus(pkg: string, activity?: string) {
    let previous = "";
    await until("focus on " + pkg, async () => {
      const window = await shell(focus + " || true");
      const current =
        window.match(
          /mCurrentFocus=Window\{[^}]*\bu0 ([\w.]+\/[\w.$]+)\}/,
        )?.[1] ?? "";
      const stable = previous === current && current.startsWith(pkg + "/");
      previous = current;
      return stable && (!activity || current === activity);
    });
    return previous;
  }

  // Recheck user, role and the exact focused window immediately before each key.
  async function key(target: string, keycode: "ASSIST" | "BACK" | "SHORTCUT") {
    const input =
      keycode === "SHORTCUT"
        ? "input keyboard keycombination KEYCODE_META_LEFT KEYCODE_SPACE"
        : `input keyevent KEYCODE_${keycode}`;
    await shell(
      `[ "$(${boot})" = ${id} ] && [ "$(am get-current-user)" = 0 ] && ` +
        `[ "$(${holders})" = ${assistant} ] && [ "$(${setting})" = ${component} ] && ` +
        `${focus} | grep -Fq ' u0 ${target}}' && ${input}`,
      10000,
    );
  }

  async function exercise(
    from: string,
    pkg: string,
    intent: string,
    loaded?: () => boolean,
  ) {
    const result = await shell(
      `am start -W --user 0 -p ${pkg} ${intent}`,
      30000,
    );
    if (!/^Status: ok$/m.test(result))
      throw Error("Assist source launch failed: " + from);
    if (loaded) await until("blank local page", async () => loaded());
    const source = await waitFocus(pkg);
    const invoke = async (keycode: "ASSIST" | "SHORTCUT") => {
      await key(source, keycode);
      const panel = await waitFocus(assistant);
      if (
        panel !== component &&
        panel !== assistant + "/" + assistant + ".AssistActivity"
      )
        throw Error("Unexpected assist activity");
      await key(panel, "BACK");
      await waitFocus(pkg, source);
    };
    await invoke("ASSIST");
    record("assist key", { from, pkg, returned: true });
    if (lineage && mode === "panel" && power) {
      await invoke("SHORTCUT");
      record("assistant shortcut", {
        from,
        pkg,
        returned: true,
        keys: "META_LEFT+SPACE",
      });
    }
  }

  let failed: { cause: unknown } | undefined;
  try {
    await shell(`cmd role add-role-holder ${role} ${assistant}`, 10000);
    // VoiceInteractionManagerService applies the role to Settings asynchronously.
    await until(
      "role activation",
      async () =>
        (await shell(holders)) === assistant &&
        (await shell(setting)) === component,
    );
    record("assistant role active", { mode });
    await exercise(
      "home",
      "com.android.launcher3",
      "-a android.intent.action.MAIN -c android.intent.category.HOME",
    );
    await exercise(
      "settings",
      "com.android.settings",
      "-a android.settings.SETTINGS",
    );

    if (power && mode === "panel") {
      const { testPower } = await import("./power");
      await testPower(shell, record);
    }
    const path = "/" + crypto.randomUUID();
    let seen = false;
    const web = Bun.serve({
      hostname: "127.0.0.1",
      port: 0,
      fetch(request) {
        if (request.method !== "GET" || new URL(request.url).pathname !== path)
          return new Response(null, { status: 404 });
        seen = true;
        return new Response("<!doctype html><title></title>", {
          headers: { "Content-Type": "text/html", "Cache-Control": "no-store" },
        });
      },
    });
    try {
      await exercise(
        "browser",
        lineage ? "org.lineageos.jelly" : "org.chromium.webview_shell",
        `-a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d http://10.0.2.2:${web.port}${path}`,
        () => seen,
      );
    } finally {
      await web.stop(true);
    }
  } catch (cause) {
    failed = { cause };
  }
  try {
    // Even a timed-out add can have committed. Never clear other holders.
    if ((await shell(boot)) !== id)
      throw Error("Guest changed before role cleanup");
    const current = await shell(holders);
    if (current && current !== assistant)
      throw Error("Assistant role changed during test");
    if (current === assistant)
      await shell(`cmd role remove-role-holder ${role} ${assistant}`, 10000);
    await until("role cleanup", empty);
    record("assistant role restored");
  } catch (cleanup) {
    if (!failed) throw cleanup;
    throw new AggregateError(
      [failed.cause, cleanup],
      `Assist test and role cleanup failed (${failed.cause}, ${cleanup})`,
    );
  }
  if (failed) throw failed.cause;
}
