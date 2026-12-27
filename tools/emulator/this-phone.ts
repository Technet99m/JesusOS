import { requireRuntime } from "./runtime-identity";
import { randomInt } from "node:crypto";
import { join } from "node:path";
import { checkLineageShell } from "./identity";
import type { RecordStep } from "./live-t3";

type Command = (
  args: string[],
  ms?: number,
  input?: Uint8Array,
) => Promise<string>;
const app = "org.jesusos.assistant";
const driver = "org.jesusos.jellyselectiontests";
const launch =
  "-a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n " +
  app +
  "/.T3Activity";

// Never supply credentials, a server URL, a role, a settings write or a thread ID.
export async function thisPhone(
  dir: string,
  boot: string,
  command: Command,
  record: RecordStep,
  reboot: () => Promise<string>,
  restartKit?: string,
) {
  const sh = (line: string, ms = 10000) => command(["shell", line], ms);
  const title = "Parcel" + randomInt(10000000, 100000000);
  async function check(id: string) {
    await checkLineageShell(command, id);
    const role = await sh(
      "cmd role get-role-holders --user 0 android.app.role.ASSISTANT",
    );
    const selected = await sh(
      "settings --user 0 get secure voice_interaction_service",
    );
    const policy = await sh(
      "dumpsys window policy | grep -m1 mLongPressOnPowerBehavior || true",
    );
    const entries = await sh(
      "cmd package query-activities --brief --components --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p " +
        app,
    );
    const checks = {
      role: role === app,
      service: selected === app + "/.JesusVoiceService",
      power: policy.includes("LONG_PRESS_POWER_ASSISTANT"),
      launcher: entries.includes(app + "/.T3Activity"),
    };
    record("This phone defaults", checks);
    return checks;
  }
  async function phase(name: string) {
    const lines = (
      await sh(
        "am instrument -w -r --user 0 -e phase " +
          name +
          " -e title " +
          title +
          " " +
          driver +
          "/.T3Tests",
        405000,
      )
    ).split(/\r?\n/);
    if (
      !lines.includes("INSTRUMENTATION_RESULT: result=PASS") ||
      !lines.includes("INSTRUMENTATION_RESULT: passed=" + name) ||
      lines.at(-1) !== "INSTRUMENTATION_CODE: -1"
    ) {
      const num = lines
        .join("\n")
        .match(/^INSTRUMENTATION_RESULT: line=(\d{1,5})$/m)?.[1];
      const issue = lines
        .join("\n")
        .match(/^INSTRUMENTATION_RESULT: failed=([a-z_]{1,32})$/m)?.[1];
      throw Error(
        "Local thread UI failed at " +
          name +
          " (" +
          (issue ?? "unknown") +
          ") line " +
          (num ?? "?"),
      );
    }
    record("This phone UI", { phase: name });
  }
  async function diagnostics() {
    const state = await sh("getprop init.svc.jesus-runtime");
    const unlocked = await sh("getprop sys.user.0.ce_available");
    record("Runtime service", {
      state: /^(running|stopped|restarting)$/.test(state) ? state : "absent",
      unlocked: unlocked === "true",
    });
    const lines = await sh(
      "logcat -d -b all -v raw -t 8000 | grep -E '(jesus_runtime|jesus_client|jesus-runtime|jesusd|/product/bin/jos)' | tail -40",
    );
    for (const line of lines.split(/\r?\n/)) {
      const avc = line.match(
        /avc:\s+denied\s+\{ ([a-z_ ]+) \}.*scontext=u:r:([a-z0-9_]+).*tcontext=u:(?:r|object_r):([a-z0-9_]+).*tclass=([a-z0-9_]+)/,
      );
      if (avc)
        record("Service policy denial", {
          access: avc[1],
          source: avc[2],
          type: avc[3],
          object: avc[4],
        });
      const failure = line.match(
        /(?:exited with status|killed by signal|received signal|exit code) (\d+)/,
      );
      if (failure) record("Runtime service exit", { code: Number(failure[1]) });
    }
    const processes = await sh(
      "ps -A -o LABEL,UID,NAME | grep -E '(jesus_client|jesus_runtime)' | head -12",
    );
    for (const line of processes.split(/\r?\n/)) {
      const match = line.match(
        /^u:r:(jesus_runtime|jesus_client):\S+\s+(\d+)\s+(t3|jesusd|t3bridge|org\.jesusos\.assistant)$/,
      );
      if (match)
        record("Runtime process", {
          domain: match[1],
          uid: Number(match[2]),
          name: match[3],
        });
    }
    const errors = await sh(
      "logcat -d -b crash -v raw -t 200 | grep -Eo 'signal [0-9]+|syscall [0-9]+|SIG[A-Z]{3,10}|[a-zA-Z.]+Exception' | tail -10",
    );
    for (const line of errors.split(/\r?\n/))
      if (
        /^(?:signal \d+|syscall \d+|SIG[A-Z]{3,10}|[a-zA-Z.]+Exception)$/.test(
          line,
        )
      )
        record("Guest crash signal", { line });
  }
  try {
    const defaults = await check(boot);
    await diagnostics();
    const installed = await command(
      ["install", "-t", "--user", "0", join(dir, "JellySelectionTests.apk")],
      60000,
    );
    if (!/^Success$/m.test(installed))
      throw Error("Thread driver install failed");
    let homeError: unknown;
    try {
      await phase("t3_home");
    } catch (error) {
      if (!String(error).includes("(home_missing)")) throw error;
      // Keep collecting independent integration results, but never pass without Home.
      homeError = error;
      record("Missing Home icon", {});
      await sh("am start -W --user 0 " + launch, 20000);
      await phase("t3_ready");
    }
    if (Object.values(defaults).includes(false))
      throw Error("Missing first boot defaults");
    await sh("am start -W --user 0 -a android.settings.SETTINGS", 20000);
    await sh("input keyevent --duration 1000 KEYCODE_POWER");
    await phase("t3_create");
    await requireRuntime(sh, record);
    await diagnostics();
    await sh("am force-stop --user 0 " + app);
    await sh("am start -W --user 0 " + launch, 20000);
    await phase("t3_verify");
    record("Local thread after restart", {});
    await sh("am start -W --user 0 -a android.settings.SETTINGS", 20000);
    await sh("input keyboard keycombination KEYCODE_META_LEFT KEYCODE_SPACE");
    await phase("t3_verify");
    record("Local thread via Meta+Space", {});
    const next = await reboot();
    if (Object.values(await check(next)).includes(false))
      throw Error("Lost defaults after reboot");
    await diagnostics();
    await sh("input keyevent --duration 1000 KEYCODE_POWER");
    await phase("t3_verify");
    await requireRuntime(sh, record);
    record("Local thread after reboot", {});
    if (restartKit) {
      const { restartRuntime } = await import("./runtime-restart");
      await restartRuntime(restartKit, next, command, record);
      await checkLineageShell(command, next);
      await sh("am start -W --user 0 " + launch, 20000);
      await phase("t3_verify");
      await requireRuntime(sh, record);
      record("Local thread after service restart", {});
    }
    if (homeError) throw homeError;
  } finally {
    await diagnostics();
  }
}
