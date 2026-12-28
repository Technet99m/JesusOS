import { randomInt } from "node:crypto";
import { GuestIdentityError, checkLineageShell } from "./identity";
import type { RecordStep } from "./live-t3";

type Command = (
  args: string[],
  ms?: number,
  input?: Uint8Array,
) => Promise<string>;
type Phase = "lock_cancel" | "lock_wrong" | "lock_later" | "lock_unlock";
const driver = "org.jesusos.jellyselectiontests/.LockTests";

// Five digits: Android can confirm longer PINs without the Enter key.
const newPin = () => String(randomInt(100000)).padStart(5, "0");

// Accept one exact result. Never repeat any other instrumentation output.
export function checkLockResult(phase: Phase, output: string) {
  const lines = output
    .split(/\r?\n/)
    .filter((line) => line.startsWith("INSTRUMENTATION_"));
  if (
    lines.length === 3 &&
    lines.includes("INSTRUMENTATION_RESULT: result=PASS") &&
    lines.includes("INSTRUMENTATION_RESULT: passed=" + phase) &&
    lines[2] === "INSTRUMENTATION_CODE: -1"
  )
    return;
  const field = (pattern: RegExp) =>
    lines.map((line) => line.match(pattern)?.[1]).find(Boolean) ?? "unknown";
  throw Error(
    `Lock screen test failed at ${phase} (${field(/^INSTRUMENTATION_RESULT: failed=([a-z_]{1,32})$/)}) line ${field(/^INSTRUMENTATION_RESULT: line=(\d{1,5})$/)}`,
  );
}

// Only for a disposable guest with no screen lock, dark theme off, and
// JellySelectionTests, Phone Use and agent mode ready. Take no screenshots
// meanwhile. runModel is called once, after Phone Use has accepted the
// request, and must verify the result itself. The phone stays unlocked for it.
export async function testLock(
  boot: string,
  command: Command,
  record: RecordStep,
  runModel: () => Promise<void>,
) {
  const shell = (line: string, ms = 10000) => command(["shell", line], ms);
  const pin = newPin();
  let wrong = newPin();
  while (wrong === pin) wrong = newPin();

  // Errors and host process lists can include a command, so PINs go to stdin.
  // Android repeats a new PIN in its reply, so only the exit status is kept.
  async function lockSettings(line: string) {
    const output = await command(
      [
        "shell",
        `read -r pin; locksettings ${line} >/dev/null 2>&1 </dev/null; echo RC=$?`,
      ],
      15000,
      Buffer.from(pin + "\n"),
    );
    return output === "RC=0";
  }
  async function phase(name: Phase) {
    const until = performance.now() + 30000;
    while (
      (await shell(
        "dumpsys accessibility | grep -cF 'Service[label=Phone Use,' || true",
      )) !== "1"
    ) {
      if (performance.now() >= until) throw Error("Phone Use is not connected");
      await Bun.sleep(500);
    }
    const secret =
      name === "lock_wrong" ? "wrong" : name === "lock_cancel" ? "" : "pin";
    const output = await command(
      [
        "shell",
        `read -r value; am instrument -w -r --user 0 -e phase ${name} ${secret && `-e ${secret} "$value" `}${driver} 2>/dev/null </dev/null`,
      ],
      135000,
      Buffer.from((secret === "wrong" ? wrong : secret ? pin : "") + "\n"),
    );
    try {
      checkLockResult(name, output);
    } catch (error) {
      record("Lock screen check failed", {
        phase: name,
        reason: String(error),
      });
      throw error;
    }
    record("Lock screen", { phase: name });
  }
  async function requireLight() {
    if ((await shell("cmd uimode night")) !== "Night mode: no")
      throw Error("Dark theme is not off");
  }
  // Removes the PIN with the PIN itself, then leaves the phone unlocked.
  async function restore(disabled: string) {
    await checkLineageShell(command, boot);
    // Without a PIN, this succeeds only if no lock is set.
    if (!(await lockSettings("verify"))) {
      if (!(await lockSettings('clear --old "$pin"')))
        throw Error("Temporary PIN removal failed");
      if (!(await lockSettings("verify")))
        throw Error("Temporary PIN is still set");
    }
    await shell("locksettings set-disabled " + disabled);
    if ((await shell("locksettings get-disabled")) !== disabled)
      throw Error("Lock screen setting was not restored");
    await shell("input keyevent KEYCODE_WAKEUP");
    await shell("wm dismiss-keyguard");
    // The lock service returns before the keyguard animation completes.
    await Bun.sleep(1800);
    record("Temporary PIN removed", {});
  }

  await checkLineageShell(command, boot);
  await requireLight();
  const disabled = await shell("locksettings get-disabled");
  if (!["true", "false"].includes(disabled))
    throw Error("Unknown lock screen setting");
  if (!(await lockSettings("verify")))
    throw Error("Expected a guest without a screen lock");
  let failure: unknown;
  try {
    if (!(await lockSettings('set-pin "$pin"')))
      throw Error("Temporary PIN setup failed");
    record("Temporary PIN set", {});
    for (const name of ["lock_cancel", "lock_wrong", "lock_later"] as const) {
      await phase(name);
      await requireLight();
    }
    record("Unsent requests changed nothing", {});
    await phase("lock_unlock");
    await runModel();
    await checkLineageShell(command, boot);
  } catch (error) {
    // Never touch a guest that is no longer the expected one.
    if (error instanceof GuestIdentityError) throw error;
    failure = error;
  }
  try {
    await restore(disabled);
  } catch (error) {
    record("Lock screen cleanup failed", {});
    if (error instanceof GuestIdentityError || !failure) throw error;
    throw Error(String(failure) + " / cleanup: " + String(error));
  }
  if (failure) throw failure;
}

// A fresh disposable phone only. Test the signed production controller
// before any lab replacement. No account, grant, screen or task is used.
export async function checkPhoneRuntime(
  boot: string,
  command: Command,
  record: RecordStep,
) {
  await checkLineageShell(command, boot);
  const sh = (line: string, ms = 10000) => command(["shell", line], ms);
  const agent = "org.jesusos.phoneagent";
  if (
    (await sh("pm path --user 0 " + agent)) !==
    "package:/product/app/JesusPhoneAgent/JesusPhoneAgent.apk"
  )
    throw Error("Missing production controller");
  const keys = [
    "enabled_accessibility_services",
    "accessibility_enabled",
  ] as const;
  const settings = "settings --user 0 ";
  const [services, enabled] = await Promise.all(
    keys.map((k) => sh(settings + "get secure " + k)),
  );
  if (services !== "null" || !["null", "0"].includes(enabled))
    throw Error("Accessibility already configured");
  try {
    await sh(
      settings +
        "put secure enabled_accessibility_services " +
        agent +
        "/.AgentService",
    );
    await sh(settings + "put secure accessibility_enabled 1");
    const end = performance.now() + 20000;
    while (
      (await sh(
        "dumpsys accessibility | grep -cF 'Service[label=Phone Use,' || true",
      )) !== "1"
    ) {
      if (performance.now() >= end) throw Error("Controller did not connect");
      await Bun.sleep(400);
    }
    await checkLineageShell(command, boot);
    const result = await sh(
      "content call --uri content://org.jesusos.assistant.ask --user 0 --method preflight",
      40000,
    );
    const checks = {
      auth: result.includes("auth=true"),
      model: result.includes("model=true"),
      runtime: result.includes("runtime=true"),
      controller: result.includes("controller=true"),
    };
    record("Guest provider and controller checks", checks);
    if (!Object.values(checks).every(Boolean))
      throw Error("Guest preflight failed");
  } finally {
    await checkLineageShell(command, boot);
    await sh(settings + "delete secure enabled_accessibility_services");
    await sh(
      settings +
        (enabled === "null"
          ? "delete secure accessibility_enabled"
          : "put secure accessibility_enabled 0"),
    );
    if (
      (await sh(settings + "get secure enabled_accessibility_services")) !==
        services ||
      (await sh(settings + "get secure accessibility_enabled")) !== enabled
    )
      throw Error("Accessibility cleanup failed");
    record("Controller setup restored", {});
  }
}
