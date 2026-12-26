// Optional, isolated Lineage userdebug test. Never attach to an existing phone.
import { join } from "node:path";
import { AdbFailure } from "./host";

type Command = (args: string[], ms?: number) => Promise<string>;
type Action = "enable" | "disable" | "verify_off";
type RecordStep = (step: string, data: object) => void;

export function verifyDebugResult(action: Action, output: string) {
  const lines = output.trim().split(/\r?\n/);
  const prefix = "INSTRUMENTATION_RESULT: ";
  function field(name: string) {
    const key = prefix + name + "=";
    const found = lines.filter((l) => l.startsWith(key));
    return found.length === 1 ? found[0].slice(key.length) : "";
  }
  if (
    lines.at(-1) !== "INSTRUMENTATION_CODE: -1" ||
    lines
      .slice(0, -1)
      .some((l) =>
        /^INSTRUMENTATION_(CODE|FAILED)|^INSTRUMENTATION_RESULT: failed=/.test(
          l,
        ),
      ) ||
    field("action") !== action ||
    field("result") !== "PASS" ||
    field("rooted_debugging") !==
      (action === "enable" ? "on" : action === "disable" ? "requested" : "off")
  ) {
    const line = field("line");
    const stage = field("failed");
    const known = [
      "setup",
      "open_developer",
      "open_about",
      "find_build",
      "tap_build",
      "find_debug",
      "check_initial",
      "toggle",
      "reopen",
      "verify",
    ];

    throw Error(
      "Debug settings " +
        action +
        " failed at " +
        (known.includes(stage) ? stage : "unknown") +
        " line " +
        (/^\d{1,5}$/.test(line) ? line : "unknown"),
    );
  }
}

// Check the same kernel instance, authenticated shell, user and policy on both sides.
async function check(command: Command, boot: string) {
  const result = await command(
    [
      "shell",
      "cat /proc/sys/kernel/random/boot_id && id -u && am get-current-user && getenforce && getprop ro.adb.secure && getprop ro.build.type && getprop ro.product.name && getprop ro.lineage.build.version && getprop ro.boot.qemu",
    ],
    5000,
  );
  if (
    result.split(/\s+/).join(" ") !==
    boot + " 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1"
  )
    throw Error("Unexpected debug settings guest or bridge");
}

export async function withDebugSettings(
  dir: string,
  boot: string,
  command: Command,
  record: RecordStep,
  run: () => Promise<void>,
) {
  const pkg = "org.jesusos.debugsettingstests";
  const shell = (cmd: string) => command(["shell", cmd], 5000);
  const reconnect = async () => {
    const deadline = performance.now() + 30000;
    for (;;) {
      try {
        await check(command, boot);
        return;
      } catch (error) {
        if (!(error instanceof AdbFailure) || performance.now() >= deadline)
          throw error;
        await Bun.sleep(1000);
      }
    }
  };
  const action = async (op: Action) => {
    if (op !== "enable") await shell("am force-stop --user 0 " + pkg);
    await shell("input keyevent KEYCODE_WAKEUP");
    await shell("wm dismiss-keyguard");
    await shell("input keyevent KEYCODE_HOME");
    const deadline = performance.now() + 8000;
    while (
      !/\bu0 com\.android\.launcher3\//.test(
        await shell("dumpsys window | grep -m 1 mCurrentFocus || true"),
      )
    ) {
      if (performance.now() >= deadline) throw Error("Launcher not focused");
      await Bun.sleep(250);
    }
    const master = await shell(
      "settings get global development_settings_enabled",
    );
    if (master !== "1" && (op !== "enable" || !["0", "null"].includes(master)))
      throw Error("Unexpected Developer options state");
    const developer = master === "1" ? "enabled" : "disabled";
    const output = await command(
      [
        "shell",
        "am instrument -w -r --user 0 -e action " +
          op +
          " -e developer " +
          developer +
          " " +
          pkg +
          "/.DebugSettingsTests",
      ],
      60000,
    ).catch((error) => {
      // Only a lost disable reply can be resolved by an independent read.
      if (op === "disable" && error instanceof AdbFailure) return null;
      throw error;
    });
    if (output === null) record("Rooted debugging disable reply lost", {});
    else verifyDebugResult(op, output);
  };
  await check(command, boot);
  const installed = await command(
    ["install", "-t", "--user", "0", join(dir, "DebugSettingsTests.apk")],
    60000,
  );
  if (!/^Success$/m.test(installed))
    throw Error("Failed to install debug settings driver");
  let failure: unknown;
  try {
    await action("enable");
    record("Rooted debugging enabled", { via: "Settings" });
    await check(command, boot);
    await run();
  } catch (error) {
    failure = error;
  }
  try {
    // Never click again on a lost disable reply. A fresh Settings window
    // reads the bridge service state again after adbd restarts.
    await reconnect();
    await action("disable");
    await Bun.sleep(1000);
    await reconnect();
    await action("verify_off");
    await check(command, boot);
    record("Rooted debugging disabled", {
      via: "Settings",
      uid: 2000,
      secure: true,
    });
    if ((await shell("pm uninstall --user 0 " + pkg)) !== "Success")
      throw Error("Debug settings driver removal failed");
  } catch (error) {
    record("Debug settings cleanup failed", {});
    if (failure) throw Error(String(failure) + " / cleanup: " + String(error));
    throw error;
  }
  if (failure) throw failure;
}
