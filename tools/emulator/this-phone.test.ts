import { expect, test } from "bun:test";
import { thisPhone } from "./this-phone";

const app = "org.jesusos.assistant";
function fixture(failure = "") {
  let boot = "a";
  const phases: string[] = [],
    actions: string[] = [];
  const titles = new Set<string>();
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
    if (line.startsWith("getprop "))
      return line.includes("ce_available") ? "true" : "running";
    if (line === "ps -A -o LABEL,UID,PID,PPID,NAME")
      return failure === "no_server"
        ? ""
        : "u:r:jesus_runtime:s0 5901 55 1 jesusd\nu:r:jesus_runtime:s0 5901 60 55 t3";
    if (line.startsWith("logcat ") || line.startsWith("ps ")) return "";
    if (line.startsWith("am instrument ")) {
      const match = line.match(/-e phase (t3_\w+) -e title (Parcel[0-9]{8}) /)!;
      phases.push(match[1]);
      titles.add(match[2]);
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
  return { run, actions, phases, titles };
}

test("one thread through Home, Power, app restart and reboot without provisioning it", async () => {
  const ctx = fixture();
  await ctx.run();
  expect(ctx.phases).toEqual([
    "t3_home",
    "t3_create",
    "t3_verify",
    "t3_verify",
    "t3_verify",
  ]);
  expect(ctx.titles.size).toBe(1);
  expect(
    ctx.actions.filter((line) => line.endsWith("KEYCODE_POWER")),
  ).toHaveLength(2);
});
test("missing assistant role fails without assigning a replacement", async () => {
  for (const boot of ["a", "b"]) {
    const ctx = fixture(boot);
    await expect(ctx.run()).rejects.toThrow("defaults");
    expect(ctx.phases.filter((p) => p === "t3_create")).toHaveLength(
      boot === "a" ? 0 : 1,
    );
  }
});
test("a failed create never replays or reports unexpected driver text", async () => {
  const ctx = fixture("t3_create");
  await expect(ctx.run()).rejects.toThrow("t3_create (unknown) line ?");
  expect(ctx.phases).toEqual(["t3_home", "t3_create"]);
});

test("an answering client alone cannot prove a running guest server", async () => {
  await expect(fixture("no_server").run()).rejects.toThrow(
    "No stable managed T3 server",
  );
}, 8000);
