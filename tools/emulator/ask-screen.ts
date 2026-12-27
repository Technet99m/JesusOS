import { randomInt } from "node:crypto";
import { join } from "node:path";
import { AdbFailure, checkCancelled } from "./host";
import { answer, requestId, requestFrom, type AskRequest } from "./ask-model";
import { checkLineageShell, GuestIdentityError } from "./identity";
import type { RecordStep } from "./live-t3";

const app = "org.jesusos.assistant";
const driver = "org.jesusos.jellyselectiontests";
const uri = "content://" + app + ".ask";
const role = "--user 0 android.app.role.ASSISTANT";
const voice = app + "/.JesusVoiceService";
const screenAccess = app + " READ_SCREEN_CONTEXT";
const digest = (s: string) =>
  new Bun.CryptoHasher("sha256").update(s).digest("hex");
type Command = (
  args: string[],
  ms?: number,
  input?: Uint8Array,
) => Promise<string>;

async function waitFor(
  name: string,
  check: () => Promise<boolean>,
  ms = 15000,
) {
  const until = performance.now() + ms;
  do {
    if (await check()) return;
    await Bun.sleep(400);
  } while (performance.now() < until);
  throw Error("Timeout at " + name);
}

type Shell = (line: string) => Promise<string>;

// Whether the built-in assistant holds the role. Never continue past another holder.
async function selected(sh: Shell) {
  const holders = await sh("cmd role get-role-holders " + role);
  if (holders && holders !== app)
    throw Error("Another assistant holds the role");
  return holders === app;
}
const voiceSetting = (sh: Shell) =>
  sh("settings --user 0 get secure voice_interaction_service");
const waitForVoice = (sh: Shell) =>
  waitFor(
    "assistant role",
    async () => (await selected(sh)) && (await voiceSetting(sh)) === voice,
  );

// Screen access is granted to a UID, so it must belong to the built-in app alone.
async function checkBuiltIn(sh: Shell) {
  if (
    (await sh("pm path --user 0 " + app)) !==
    "package:/product/app/JesusAssistant/JesusAssistant.apk"
  )
    throw Error("Expected the built-in assistant");
  // The name filter also matches longer package names.
  const uid = (await sh("pm list packages -U --user 0 " + app))
    .split(/\r?\n/)
    .map((line) => /^package:(\S+) uid:(\d+)$/.exec(line))
    .find((row) => row?.[1] === app)?.[2];
  if (
    !uid ||
    (await sh("pm list packages --user 0 --uid " + uid)) !==
      "package:" + app + " uid:" + uid
  )
    throw Error("Unexpected assistant UID");
}

async function access(sh: Shell) {
  const result = await sh("cmd appops get --user 0 " + screenAccess);
  const modes = [
    ...result.matchAll(/\b(?:READ_SCREEN_CONTEXT|Default mode): ([a-z]+)/g),
  ].map((match) => match[1]);
  // Android also treats "default" as allowed for this one operation.
  if (modes.some((value) => value === "allow" || value === "default"))
    return "allowed";
  return modes.length &&
    modes.every((value) => value === "ignore" || value === "deny")
    ? "denied"
    : "unknown";
}
async function requireNoAccess(sh: Shell) {
  if ((await access(sh)) !== "denied")
    throw Error("Screen access is not off by default");
}

// Fixed words only. Never record raw settings, package names or window titles.
async function agentState(sh: Shell) {
  const read = async (line: string) => {
    try {
      return await sh(line + " || true");
    } catch {
      checkCancelled();
      return undefined;
    }
  };
  const name = (value: string | undefined, expected: string) =>
    value === undefined
      ? "unknown"
      : value === expected
        ? "assistant"
        : ["", "null"].includes(value)
          ? "none"
          : "other";
  const service = await read(
    "settings --user 0 get secure voice_interaction_service",
  );
  const bound = await read(
    "dumpsys voiceinteraction | grep -m 1 -F 'mService=android.service.voice.IVoiceInteractionService'",
  );
  const component = await read(
    "dumpsys package " + app + " | grep -A 9 -F ' enabledComponents:'",
  );
  const power = await read("dumpsys power | grep -m 1 mWakefulness=");
  const lock = await read("dumpsys window policy | grep -m 1 showing=");
  return {
    role: name(await read("cmd role get-role-holders " + role), app),
    voiceService: name(service, voice),
    serviceBound: bound === undefined ? "unknown" : bound ? "yes" : "no",
    serviceEnabled:
      component === undefined
        ? "unknown"
        : component.includes(app + ".JesusVoiceService")
          ? "yes"
          : "no",
    screenAccess: await access(async (line) => (await read(line)) ?? ""),
    awake: power ? (/=Awake\b/.test(power) ? "yes" : "no") : "unknown",
    locked: /showing=(true|false)/.exec(lock ?? "")?.[1] ?? "unknown",
  };
}

class ImageHostRefused extends Error {}

// Register only for the explicit image lab. Ordinary health checks, the photo
// picker and phone actions must never select a destination for a picture.
export async function withImageHost(
  command: Command,
  boot: string,
  run: (renew: () => Promise<void>) => Promise<void>,
) {
  const set = async (method: "connect" | "disconnect") => {
    await checkLineageShell(command, boot);
    const result = await command(
      ["shell", "content call --uri " + uri + " --user 0 --method " + method],
      8000,
    );
    if (method === "connect" && result === "Result: Bundle[{data=refused}]")
      throw new ImageHostRefused("Phone unavailable for image questions");
    if (result !== "Result: Bundle[{data=" + method + "ed}]")
      throw Error("Image host " + method + " failed");
  };
  let completed = false;
  try {
    await set("connect");
    await run(() => set("connect"));
    completed = true;
  } finally {
    // Also close a grant whose connect reply was lost. If the guest is
    // unreachable the registration expires in the app.
    // SIGINT also stops the private adb server and the disposable guest.
    // Preserve the original error if teardown has already started.
    try {
      await set("disconnect");
    } catch (error) {
      if (completed) throw error;
    }
  }
}

export function bridge(command: Command, boot: string, model = answer) {
  const guard = () => checkLineageShell(command, boot);
  async function status(id?: string) {
    await guard();
    const result = await command(
      [
        "shell",
        "content call --uri " +
          uri +
          " --user 0 --method status" +
          (id ? " --arg " + id : ""),
      ],
      8000,
    );
    const state =
      /^Result: Bundle\[\{data=(idle|claimed|queued|completed|failed|stopped|unconfirmed|unsent)\}\]$/.exec(
        result,
      )?.[1];
    if (!state) throw Error("Image provider unavailable");
    return state;
  }
  async function deliver(check?: (input: AskRequest) => void) {
    if ((await status()) !== "queued") throw Error("Missing image approval");
    const data = await command(
      ["shell", "-T", "content read --uri " + uri + "/request --user 0"],
      25000,
    );
    const id = requestId(data);
    const claimed = async () => {
      if ((await status(id)) !== "claimed") throw Error("Claim expired");
      checkCancelled();
    };
    let response = "";
    let error: unknown;
    try {
      const request = requestFrom(data);
      check?.(request);
      await claimed();
      // Revocation ends the local worker even if a provider has already received
      // the request. Never leave a pending status command racing the next turn.
      const controller = new AbortController();
      let checking: Promise<void> | undefined;
      const poll = setInterval(() => {
        if (checking) return;
        checking = claimed()
          .catch((e) => controller.abort(e))
          .finally(() => {
            checking = undefined;
          });
      }, 2000);
      try {
        response = await model(request, claimed, controller.signal);
      } finally {
        clearInterval(poll);
        await checking;
        controller.signal.throwIfAborted();
      }
    } catch (e) {
      error = e;
    }
    // Fail the matching claim even if Android and the host disagree on validation.
    // A stopped or replaced request must never count as delivery.
    try {
      await claimed();
      await command(
        ["shell", "-T", "content write --uri " + uri + "/result --user 0"],
        25000,
        Buffer.from(JSON.stringify({ id, answer: response })),
      );
      await waitFor(
        "result receipt",
        async () => {
          const receipt = await status(id);
          if (receipt === "claimed") return false;
          if (receipt !== (response ? "completed" : "failed"))
            throw Error("Response unconfirmed");
          return true;
        },
        5000,
      );
    } catch (receiptError) {
      if (!error || receiptError instanceof GuestIdentityError)
        throw receiptError;
    }
    if (error) throw error;
    return response;
  }
  return { status, deliver };
}

async function install(dir: string, command: Command) {
  if (
    (
      await command(
        ["install", "-t", "--user", "0", join(dir, "JellySelectionTests.apk")],
        60000,
      )
    )
      .split(/\r?\n/)
      .at(-1) !== "Success"
  )
    throw Error("Question driver install failed");
}
function phases(command: Command, record: RecordStep) {
  return async function phase(name: string, args = "") {
    const lines = (
      await command(
        [
          "shell",
          "am instrument -w -r --user 0 -e phase " +
            name +
            args +
            " " +
            driver +
            "/." +
            (name === "picker" ? "PickerTests" : "AskTests"),
        ],
        90000,
      )
    ).split(/\r?\n/);
    if (
      !lines.includes("INSTRUMENTATION_RESULT: result=PASS") ||
      !lines.includes("INSTRUMENTATION_RESULT: passed=" + name) ||
      lines.at(-1) !== "INSTRUMENTATION_CODE: -1"
    ) {
      const line = lines
        .join("\n")
        .match(/^INSTRUMENTATION_RESULT: line=(\d{1,5})$/m)?.[1];
      throw Error("Question UI failed at " + name + " line " + (line ?? "?"));
    }
    record("Question phone", { phase: name });
  };
}

export async function mode(command: Command) {
  const value = await command([
    "shell",
    "content call --uri " + uri + " --user 0 --method mode",
  ]);
  return /^Result: Bundle\[\{data=(undecided|unsupported|off|enabled|ready)\}\]$/.exec(
    value,
  )?.[1];
}

export async function setupAgent(
  dir: string,
  boot: string,
  command: Command,
  record: RecordStep,
  enable: boolean,
  wizard = false,
) {
  await checkLineageShell(command, boot);
  const sh = (line: string) => command(["shell", line], 12000);
  const focus = () => sh("dumpsys window | grep -m 1 mCurrentFocus || true");
  if ((await mode(command)) !== "undecided")
    throw Error("Expected a fresh agent-mode build");
  await checkBuiltIn(sh);
  await selected(sh);
  await requireNoAccess(sh);
  await install(dir, command);
  // On a fresh phone drive the real LineageOS device-specific wizard step.
  // Tests which skip that wizard exercise the existing-install fallback.
  await sh(
    wizard
      ? "am start -W --user 0 -a org.lineageos.setupwizard.DEVICE_SPECIFIC -n org.lineageos.setupwizard/.system.DeviceSpecificActivity"
      : "am start -W --user 0 -a android.intent.action.ASSIST -n " +
          app +
          "/.AssistActivity",
  );
  await waitFor("agent notice", async () =>
    / u0 org\.jesusos\.assistant\/(?:org\.jesusos\.assistant)?\.(?:FirstBoot|AgentSetupActivity)\}/.test(
      await focus(),
    ),
  );
  record("Notice visible", { wizard });
  const phase = phases(command, record);
  // The integrated image selects its assistant at first boot. Older images start with none.
  const preset = await selected(sh);
  if (preset) await waitForVoice(sh);
  if (!enable) {
    await phase("ask_off");
    await waitFor("mode off", async () => (await mode(command)) === "off");
    if (preset && !(await selected(sh)))
      throw Error("Default assistant changed");
    await requireNoAccess(sh);
    record("Agent mode off", {});
    return;
  }
  await phase("ask_enable");
  await Bun.sleep(1900);
  // With the role already held, the app skips Android's assistant settings and
  // goes straight to the screen access request. Back would refuse that request.
  const next = preset
    ? / u0 com\.android\.permissioncontroller\/\S*\.RequestReadScreenContextActivity\}/
    : / u0 com\.android\.(settings|permissioncontroller)\//;
  await waitFor(
    preset ? "screen access request" : "assistant settings",
    async () => (await mode(command)) === "enabled" && next.test(await focus()),
  );
  await checkLineageShell(command, boot);
  if ((await selected(sh)) !== preset) throw Error("Assistant changed");
  if (!preset) {
    // The disposable test guest stands in for the user making the Android role choice.
    await sh("cmd role add-role-holder " + role + " " + app);
    await waitForVoice(sh);
    await sh("input keyevent KEYCODE_BACK");
    await Bun.sleep(1300);
  }
  // Neither the role nor Enable may grant this. Only Android's own request can.
  await requireNoAccess(sh);
  await phase("ask_grant");
  await waitFor(
    "agent screen access",
    async () => (await mode(command)) === "ready",
  );
  const report = await sh(
    "content call --uri " + uri + " --user 0 --method diagnostics",
  );
  if (
    !report.includes("Voice service: active") ||
    !report.includes("Screen access: granted, gesture on") ||
    report.length > 480
  )
    throw Error("Invalid diagnostic report");
  if (!(await selected(sh))) throw Error("Assistant changed");
  record("Agent mode ready", {
    role: preset ? "image default" : "test assignment",
    diagnostics: true,
  });
}

export async function askScreen(
  dir: string | undefined,
  boot: string,
  command: Command,
  record: RecordStep,
  picker: boolean,
  fast = false,
) {
  const shell = (line: string) => command(["shell", line], 12000);
  const host = bridge(command, boot);
  if ((await host.status()) !== "idle")
    throw Error("Expected unused built-in assistant");
  await checkBuiltIn(shell);
  if (picker) {
    return exerciseScreen(boot, command, record, picker, fast, host);
  }
  return withImageHost(command, boot, async (renew) => {
    if (dir)
      return exerciseScreen(boot, command, record, picker, fast, host, renew);
    let refresh = performance.now() + 240000;
    // No instrumentation, assistant assignment or screen capture by the host.
    record("Image questions enabled", { minutes: 30 });
    const until = performance.now() + 1800000;
    let failures = 0;
    while (performance.now() < until) {
      try {
        if (performance.now() >= refresh) {
          await renew();
          refresh = performance.now() + 240000;
        }
        if ((await host.status()) === "queued") {
          try {
            await host.deliver();
            record("Image response delivered", {});
          } catch (e) {
            checkCancelled();
            if (e instanceof GuestIdentityError) throw e;
            record("Image delivery failed", {
              stage:
                e instanceof Error &&
                /^Restricted Claude session failed at [a-z ]+$/.test(e.message)
                  ? e.message
                  : "bridge",
            });
          }
        }
        failures = 0;
      } catch (e) {
        // A locked guest refuses renewal. Skip delivery, keep the deadline
        // and try again on the next pass. Scripted sends must still fail.
        if (e instanceof ImageHostRefused) failures = 0;
        else if (!(e instanceof AdbFailure) || ++failures > 2) throw e;
      }
      await Bun.sleep(1500);
    }
  });
}

async function exerciseScreen(
  boot: string,
  command: Command,
  record: RecordStep,
  picker: boolean,
  fast: boolean,
  host: ReturnType<typeof bridge>,
  renew?: () => Promise<void>,
) {
  const shell = (line: string) => command(["shell", line], 12000);
  const phase = phases(command, record);
  const open = () =>
    shell(
      "am start -W --user 0 -a android.intent.action.ASSIST -n " +
        app +
        "/.AssistActivity",
    );
  const empty = async () => {
    if ((await host.status()) !== "idle") throw Error("Unexpected approval");
  };
  const preset = await selected(shell);
  // Only a completed agent setup may start with screen access.
  if (!fast) await requireNoAccess(shell);
  if (picker) {
    await open();
    await phase("picker");
    await empty();
    if ((await selected(shell)) !== preset) throw Error("Assistant changed");
    if (!fast) await requireNoAccess(shell);
    record("Photo removed", { outbox: "idle" });
    return;
  }
  const setting = (key: string) => shell("settings --user 0 get secure " + key);
  if (preset) await waitForVoice(shell);
  const original = await voiceSetting(shell);
  const assistant = await setting("assistant");
  if (
    !fast &&
    (preset
      ? assistant !== voice
      : !["", "null"].includes(original) || !["", "null"].includes(assistant))
  )
    throw Error("Set up only a fresh emulator");
  try {
    if (!fast) {
      if (!preset && original === "null")
        await shell(
          "settings --user 0 put secure voice_interaction_service ''",
        );
      await open();
      await phase("ask_setup");
      await checkLineageShell(command, boot);
      if ((await selected(shell)) !== preset) throw Error("Assistant changed");
      if (!preset) await shell("cmd role add-role-holder " + role + " " + app);
      await waitForVoice(shell);
      await waitFor(
        "voice service",
        async () =>
          !!(await shell(
            "dumpsys voiceinteraction | grep -F 'mService=android.service.voice.IVoiceInteractionService' || true",
          )),
      );
      // Holding the role must not grant this, so always answer Android's request.
      await requireNoAccess(shell);
      await open();
      await phase("ask_access");
    } else if ((await mode(command)) !== "ready")
      throw Error("Expected enabled agent mode");
    if (!renew) throw Error("Image host required");
    await renew();
    const code = String(randomInt(10000, 100000));
    await shell(
      "am start -S -W --user 0 -n " +
        driver +
        "/.ParcelActivity -e code " +
        code,
    );
    const focus = () => shell("dumpsys window | grep -m 1 mCurrentFocus");
    await Bun.sleep(2500);
    if (!(await focus()).includes(" u0 " + driver + "/"))
      throw Error("Parcel not visible");
    await checkLineageShell(command, boot);
    await shell("input keyevent KEYCODE_ASSIST");
    try {
      await waitFor("foreground screenshot", async () =>
        new RegExp(
          " u0 org\\.jesusos\\.assistant/(?:org\\.jesusos\\.assistant)?\\.AskActivity\\}",
        ).test(await focus()),
      );
    } catch (e) {
      const result = await shell(
        "content call --uri content://" +
          app +
          ".linked --user 0 --method visual_stage",
      );
      const stage = result.match(
        /data=(gesture|callbacks|context|foreground|activity|screenshot|unavailable|identity|ready)/,
      )?.[1];
      record("Screenshot unavailable", { stage: stage ?? "unknown" });
      throw e;
    }
    const questions = [
      "I am at the parcel locker. Which number should I enter? Please give the digits and explain what they are for.",
      "What did I just ask you about? Include the number again and tell me whether this is a real delivery.",
    ];
    const extra = (i: number) => " -e question '" + questions[i] + "'";
    if (!fast) {
      await phase("ask_cancel", extra(0));
      await Bun.sleep(750);
      await empty();
      record("Review cancelled", { outbox: "idle", requests: 0 });
    }
    let image = "",
      previous = "";
    for (const turn of [0, 1]) {
      await renew();
      if (fast && (await mode(command)) !== "ready")
        throw Error("Phone access changed");
      await phase(
        fast
          ? turn
            ? "ask_fast_followup"
            : "ask_fast"
          : turn
            ? "ask_followup"
            : "ask_send",
        extra(turn),
      );
      await waitFor(
        "approved image",
        async () => (await host.status()) === "queued",
      );
      const start = performance.now();
      const response = await host.deliver((r) => {
        if (
          r.source !== "Parcel Inbox (" + driver + ")" ||
          r.question !== questions[turn] ||
          r.previousQuestion !== (turn ? questions[0] : "") ||
          r.previousAnswer !== previous ||
          (turn && digest(r.png) !== image)
        )
          throw Error("Approval mismatch");
        image = digest(r.png);
      });
      const hash = digest(response);
      if (!response.includes(code)) throw Error("Parcel number mismatch");
      await phase("ask_done", " -e code " + code + " -e digest " + hash);
      record("Verified image answer", {
        turn: turn + 1,
        source: driver,
        model: "claude-sonnet-5-6",
        tools: 0,
        mcp: 0,
        replySha256: hash,
        fixtureDigits: code,
        mode: fast ? "single send" : "review",
        durationMs: Math.round(performance.now() - start),
      });
      previous = response;
    }
    // A second card is protected. A stale reply or frame must not reopen Ask.
    await shell(
      "am start -S -W --user 0 -n " +
        driver +
        "/.ParcelActivity -e code " +
        String(randomInt(10000, 100000)) +
        " --ez protected true",
    );
    await Bun.sleep(3200);
    if (!(await focus()).includes(" u0 " + driver + "/"))
      throw Error("Protected card not visible");
    await checkLineageShell(command, boot);
    await shell("input keyevent KEYCODE_ASSIST");
    await waitFor("protected fallback", async () =>
      / u0 org\.jesusos\.assistant\/(?:org\.jesusos\.assistant)?\.T3Activity\}/.test(
        await focus(),
      ),
    );
    const protectedStage = await shell(
      "content call --uri content://" +
        app +
        ".linked --user 0 --method visual_stage",
    );
    if (!/data=(activity|unavailable|context|foreground)/.test(protectedStage))
      throw Error("Unknown protected fallback");
    await empty();
    record("Protected card rejected", { outbox: "idle" });
  } finally {
    await checkLineageShell(command, boot);
    if (!fast) {
      // Take back the access this test approved, also when the role stays.
      await shell("cmd appops set --user 0 --uid " + screenAccess + " ignore");
      await requireNoAccess(shell);
      if (preset) {
        await waitForVoice(shell);
      } else {
        if (await selected(shell))
          await shell("cmd role remove-role-holder " + role + " " + app);
        await waitFor(
          "remove assistant role",
          async () => !(await selected(shell)),
        );
        if (original === "null")
          await shell(
            "settings --user 0 delete secure voice_interaction_service",
          );
      }
      record("Assistant role restored", { imageDefault: preset });
    }
  }
}

export async function checkAfterReboot(
  boot: string,
  command: Command,
  record: RecordStep,
  fast: boolean,
  timeout = 15000,
) {
  await checkLineageShell(command, boot);
  const expected = fast ? "ready" : "off";
  const sh = (line: string) => command(["shell", line], 12000);
  await checkBuiltIn(sh);
  // Fails for another holder. The integrated image must also keep its default.
  const held = await selected(sh);
  const preset =
    (await sh(
      "cmd overlay lookup android android:string/config_defaultAssistant || true",
    )) === app;
  record("Restored agent mode", {
    mode: (await mode(command)) ?? "unavailable",
    role: held,
    imageDefault: preset,
  });
  if ((fast || preset) && !held) throw Error("Assistant role lost at reboot");
  try {
    await waitFor(
      "persistent mode",
      async () => (await mode(command)) === expected,
      timeout,
    );
  } catch (cause) {
    checkCancelled();
    // A lost connection or a different guest is its own error.
    await checkLineageShell(command, boot);
    const state = await agentState(sh);
    record("Agent mode not restored", {
      expected,
      mode: (await mode(command)) ?? "unavailable",
      ...state,
    });
    // At unlock Android clears the voice service unless its app is the image's
    // default assistant or a speech recognizer is set. Older images have neither.
    if (fast && !preset && state.voiceService === "none")
      throw Error(
        "Timeout at persistent mode: voice service is not selected, and this image has no default assistant to restore it",
        { cause },
      );
    throw cause;
  }
  if (!fast) await requireNoAccess(sh);
  record("Agent choice persisted", { state: expected });
  if (!fast) return;
  await sh(
    "am start -W --user 0 -a android.intent.action.APPLICATION_PREFERENCES -n " +
      app +
      "/.AgentSettingsActivity",
  );
  await phases(command, record)("ask_off");
  await waitFor("stop agent", async () => (await mode(command)) === "off");
  const report = await sh(
    "content call --uri " + uri + " --user 0 --method diagnostics",
  );
  if (
    report !== "Result: Bundle[{data=}]" ||
    (await bridge(command, boot).status()) !== "idle"
  )
    throw Error("Stop did not revoke access");
  const pid = await sh("pidof com.android.systemui");
  await sh("input keyevent KEYCODE_HOME");
  await Bun.sleep(1200);
  await sh("input keyevent KEYCODE_ASSIST");
  await waitFor("conversation after Stop", async () =>
    / u0 org\.jesusos\.assistant\/(?:org\.jesusos\.assistant)?\.T3Activity\}/.test(
      await sh("dumpsys window | grep -m 1 mCurrentFocus || true"),
    ),
  );
  if (!pid || (await sh("pidof com.android.systemui")) !== pid)
    throw Error("System UI restarted after Stop");
  record("Stopped after reboot", { diagnostics: false, outbox: "idle" });
}
