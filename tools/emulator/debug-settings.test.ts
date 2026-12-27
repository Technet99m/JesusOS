import { checkLineageShell, GuestIdentityError } from "./identity";
import { expect, test } from "bun:test";
import { AdbFailure } from "./host";
import { withDebugSettings, verifyDebugResult } from "./debug-settings";

const boot = crypto.randomUUID();
const identity =
  boot + " 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1";
const report = (action: string) =>
  [
    "INSTRUMENTATION_RESULT: result=PASS",
    "INSTRUMENTATION_RESULT: action=" + action,
    "INSTRUMENTATION_RESULT: rooted_debugging=" +
      (action === "enable" ? "on" : action === "disable" ? "requested" : "off"),
    "INSTRUMENTATION_CODE: -1",
  ].join("\n");
test("debug settings accept one explicit state and reject ambiguous reports", () => {
  const ok = report("enable");
  verifyDebugResult("enable", ok);
  for (const bad of [
    report("disable"),
    ok.replace("=on", "=off"),
    ok.replace("PASS", "FAIL"),
    ok + "\nmore",
    ok + "\n" + ok,
    "INSTRUMENTATION_FAILED: x\n" + ok,
    "INSTRUMENTATION_RESULT: failed=setup\n" + ok,
  ])
    expect(() => verifyDebugResult("enable", bad)).toThrow();
});
function guest(
  options: {
    identity?: string;
    failedProbe?: boolean;
    lost?: boolean;
    failedEnable?: boolean;
    failedVerify?: boolean;
    alreadyDeveloper?: boolean;
    offline?: boolean;
    beforeTap?: boolean;
  } = {},
) {
  let master = options.alreadyDeveloper ? "1" : "null";
  let offline = options.offline;
  const actions: string[] = [];
  const events: string[] = [];
  const run = () =>
    withDebugSettings(
      "/fixture",
      boot,
      async (args) => {
        if (args[0] === "install") {
          expect(args).toEqual([
            "install",
            "-t",
            "--user",
            "0",
            "/fixture/DebugSettingsTests.apk",
          ]);
          return "Success";
        }
        expect(args[0]).toBe("shell");
        if (
          args[1] === "input keyevent KEYCODE_HOME" ||
          args[1] === "input keyevent KEYCODE_WAKEUP" ||
          args[1] === "wm dismiss-keyguard"
        )
          return "";
        if (
          args[1] === "am force-stop --user 0 org.jesusos.debugsettingstests"
        ) {
          if (options.beforeTap) throw new AdbFailure("before tap");
          return "";
        }
        if (args[1] === "pm uninstall --user 0 org.jesusos.debugsettingstests")
          return "Success";
        if (args[1].startsWith("dumpsys window"))
          return "mCurrentFocus=Window{123 u0 com.android.launcher3/.Launcher}";
        if (
          args[1].startsWith("cat /proc/") &&
          actions.at(-1) === "probe" &&
          offline
        ) {
          offline = false;
          throw new AdbFailure("reconnecting");
        }
        if (args[1].startsWith("cat /proc/"))
          return options.identity ?? identity;
        if (args[1] === "settings get global development_settings_enabled")
          return master;
        const parts =
          /^am instrument -w -r --user 0 -e action (enable|disable|verify_off) -e developer (enabled|disabled) org\.jesusos\.debugsettingstests\/\.DebugSettingsTests$/.exec(
            args[1],
          );
        if (!parts) throw Error("Unexpected command");
        const [, op, dev] = parts;
        actions.push(op);
        expect(dev).toBe(master === "1" ? "enabled" : "disabled");
        if (op === "enable") {
          master = "1";
          if (options.failedEnable) return report("disable");
        }
        if (op === "disable" && options.lost)
          throw new AdbFailure("restarting");
        if (op === "verify_off" && options.failedVerify)
          return report("enable");
        return report(op);
      },
      (step) => events.push(step),
      async () => {
        actions.push("probe");
        if (options.failedProbe) throw Error("probe failed");
      },
    );
  return { run, actions, events };
}
test("require the same authenticated, enforcing Lineage shell before any change", async () => {
  for (const bad of [
    identity.replace(boot, "other"),
    identity.replace("2000", "0"),
    identity.replace("Enforcing 1", "Enforcing 0"),
    identity.replace("userdebug", "user"),
    identity.replace("Enforcing", "Permissive"),
  ]) {
    const g = guest({ identity: bad });
    await expect(g.run()).rejects.toThrow("Unexpected debug");
    expect(g.actions).toEqual([]);
  }
  const g = guest({ failedEnable: true });
  await expect(g.run()).rejects.toThrow("enable failed");
  expect(g.actions).toEqual(["enable", "disable", "verify_off"]);
});
test("disable once and verify after a lost restart reply even when the probe fails", async () => {
  const g = guest({ lost: true, failedProbe: true });
  await expect(g.run()).rejects.toThrow("probe failed");
  expect(g.actions).toEqual(["enable", "probe", "disable", "verify_off"]);
  expect(g.events).toEqual([
    "Rooted debugging enabled",
    "Rooted debugging disable reply lost",
    "Rooted debugging disabled",
  ]);
});
test("fail on unverified teardown", async () => {
  const g = guest({ failedVerify: true });
  await expect(g.run()).rejects.toThrow("verify_off failed");
  expect(g.actions).toEqual(["enable", "probe", "disable", "verify_off"]);
  expect(g.events).toEqual([
    "Rooted debugging enabled",
    "Debug settings cleanup failed",
  ]);
});

test("retry an offline bridge before cleanup with Developer options already on", async () => {
  const g = guest({ alreadyDeveloper: true, offline: true });
  await g.run();
  expect(g.actions).toEqual(["enable", "probe", "disable", "verify_off"]);
});
test("do not swallow a failure before the disable tap or lose the probe error", async () => {
  const g = guest({ beforeTap: true, failedProbe: true });
  await expect(g.run()).rejects.toThrow(/probe failed.*cleanup: .*before tap/);
  expect(g.actions).toEqual(["enable", "probe"]);
  expect(g.events.at(-1)).toBe("Debug settings cleanup failed");
});

test("verify the same authenticated Lineage boot after the root transition", async () => {
  const rooted = identity.replace(" 2000 ", " 0 ");
  await checkLineageShell(async () => rooted, boot, 0);
  for (const incorrect of [
    identity,
    rooted.replace(boot, "different"),
    rooted.replace("Enforcing 1", "Enforcing 0"),
    rooted.replace(" 0 0 ", " 0 10 "),
  ]) {
    await expect(
      checkLineageShell(async () => incorrect, boot, 0),
    ).rejects.toThrow(GuestIdentityError);
  }
});
