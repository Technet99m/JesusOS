import { expect, test } from "bun:test";
import { thisPhone } from "./this-phone";

const app = "org.jesusos.assistant";
function fixture(failure = "", native = false) {
  let boot = "a";
  const phases: string[] = [],
    actions: string[] = [];
  async function command(args: string[]) {
    const [cmd, line] = args;
    if (cmd === "install") return "Success";
    if (cmd !== "shell") throw Error("Unexpected command");
    if (line.startsWith("cat /proc/sys/kernel/random/boot_id"))
      return (
        boot + " 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1"
      );
    if (line.startsWith("cmd role get-role-holders"))
      return failure === boot ? "" : app;
    if (line.startsWith("settings --user 0 get secure"))
      return app + "/.JesusVoiceService";
    if (line.startsWith("dumpsys window policy"))
      return "LONG_PRESS_POWER_ASSISTANT";
    if (line.startsWith("cmd package query-activities"))
      return app + "/.T3Activity";
    if (line === "pm list packages --user 0 org.jesusos.mobile")
      return native && !(failure === "lost" && boot === "b")
        ? "package:org.jesusos.mobile"
        : "";
    if (line.endsWith("--method visual_stage"))
      return (
        "Result: Bundle[{data=" +
        (failure === "capture" ? "ready" : "gesture") +
        "}]"
      );
    if (line.startsWith("getprop "))
      return line.includes("ce_available") ? "true" : "running";
    if (line === "ps -A -o LABEL,UID,PID,PPID,NAME")
      return failure === "no_server"
        ? ""
        : "u:r:jesus_runtime:s0 5901 55 1 jesusd\nu:r:jesus_runtime:s0 5901 60 55 t3";
    if (line.startsWith("logcat ") || line.startsWith("ps ")) return "";
    if (line.startsWith("am instrument ")) {
      const match = line.match(/-e phase (\w+) /)!;
      expect(
        line.endsWith(" org.jesusos.jellyselectiontests/.T3Tests"),
      ).toBeTrue();
      if (match[1].startsWith("prompt_")) {
        expect(actions.at(-1)).toMatch(/KEYCODE_(POWER|SPACE)$/);
        expect(line).not.toContain("--no-restart");
      } else {
        expect(line).toContain(
          " -e client " +
            (native && match[1] !== "t3_web" ? "native" : "web") +
            " ",
        );
        if (match[1] === "t3_web")
          expect(actions.at(-1)).toEndWith("/.AgentSettingsActivity");
        if (match[1] === "t3_ready" || match[1] === "t3_first")
          expect(actions.at(-1)).toEndWith("/.T3Activity");
      }
      actions.push(match[1]);
      phases.push(match[1]);
      if (failure === "home_missing" && match[1] === "t3_home")
        return "INSTRUMENTATION_RESULT: failed=home_missing\nINSTRUMENTATION_CODE: 0";
      if (failure === match[1])
        return "INSTRUMENTATION_RESULT: failed=private-contents\nINSTRUMENTATION_CODE: 0";
      return (
        "INSTRUMENTATION_RESULT: result=PASS\nINSTRUMENTATION_RESULT: passed=" +
        match[1] +
        "\nINSTRUMENTATION_CODE: -1"
      );
    }
    if (
      /^(am start |am force-stop |input keyevent --duration 1000 KEYCODE_POWER$|input keyboard keycombination KEYCODE_META_LEFT KEYCODE_SPACE$)/.test(
        line,
      )
    ) {
      actions.push(line);
      return "";
    }
    throw Error("Unexpected shell action");
  }
  const run = () =>
    thisPhone(
      ".",
      boot,
      command,
      () => {},
      async () => {
        boot = "b";
        return boot;
      },
    );
  return { run, actions, phases };
}

for (const native of [false, true]) {
  test(
    "shortcuts dismiss before explicit recovery on " +
      (native ? "native" : "web") +
      " images",
    async () => {
      const ctx = fixture("", native);
      await ctx.run();
      const web = native ? ["t3_web"] : [];
      expect(ctx.phases).toEqual([
        "t3_home",
        ...web,
        "prompt_settings",
        "t3_ready",
        ...web,
        "prompt_settings",
        "prompt_home",
        "t3_ready",
        ...web,
      ]);
      expect(
        ctx.actions.filter((line) => line.endsWith("KEYCODE_POWER")),
      ).toHaveLength(2);
      expect(
        ctx.actions.filter((line) => line.endsWith("KEYCODE_SPACE")),
      ).toHaveLength(1);
      expect(
        ctx.actions.filter((line) => line.startsWith("am force-stop")),
      ).toEqual([
        ...(native ? ["am force-stop --user 0 org.jesusos.mobile"] : []),
        "am force-stop --user 0 " + app,
      ]);
    },
  );
}

test("a launcher fallback must verify first-open sign-in and still fail Home", async () => {
  const ctx = fixture("home_missing");
  await expect(ctx.run()).rejects.toThrow("home_missing");
  expect(ctx.phases.slice(0, 2)).toEqual(["t3_home", "t3_first"]);
});

test("reject an unexpected capture, missing prompt, failed web rollback or changed launcher", async () => {
  for (const [failure, message] of [
    ["capture", "Unexpected capture stage"],
    ["prompt_settings", "dismissal failed"],
    ["prompt_home", "dismissal failed"],
    ["t3_web", "t3_web (unknown)"],
    ["lost", "client changed"],
  ]) {
    const ctx = fixture(failure, true);
    await expect(ctx.run()).rejects.toThrow(message);
  }
});

test("missing assistant role fails without assigning a replacement", async () => {
  for (const boot of ["a", "b"]) {
    const ctx = fixture(boot);
    await expect(ctx.run()).rejects.toThrow("defaults");
    expect(ctx.phases.filter((p) => p === "t3_ready")).toHaveLength(
      boot === "a" ? 0 : 1,
    );
  }
});
test("a failed page check never replays or reports unexpected driver text", async () => {
  const ctx = fixture("t3_ready");
  await expect(ctx.run()).rejects.toThrow("t3_ready (unknown) line ?");
  expect(ctx.phases).toEqual(["t3_home", "prompt_settings", "t3_ready"]);
});

test("an answering client alone cannot prove a running guest server", async () => {
  await expect(fixture("no_server").run()).rejects.toThrow(
    "No stable managed T3 server",
  );
}, 8000);
