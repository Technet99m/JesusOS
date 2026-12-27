// A pair of fake executables for smoke.test.ts. Never shell out to Android.
import {
  appendFileSync,
  existsSync,
  readFileSync,
  writeFileSync,
} from "node:fs";
import { basename } from "node:path";
import assert from "node:assert/strict";

const [mode, binary, ...args] = Bun.argv.slice(2);
const server = process.env.ANDROID_ADB_SERVER_PORT!;
const port = Number(server) - 10000;
const serial = "emulator-" + port;
assert.equal(process.env.HOME, process.cwd());
assert.equal(process.env.ADB_USB, "0");
assert.equal(process.env.ADB_MDNS, "0");
assert.equal(process.env.ADB_EMU, "0");
assert.equal(process.env.ANDROID_SERIAL, undefined);
const ini = readFileSync("avd/phone.avd/config.ini", "utf8");
const lineage = ini.includes("tag.id=lineage");
const cold = basename(process.cwd());
function listen(p: number) {
  Bun.serve({ hostname: "127.0.0.1", port: p, fetch: () => new Response() });
}
if (binary === "adb" && args[0] === "keygen") {
  assert.equal(args[1], process.cwd() + "/.android/adbkey");
  writeFileSync(".android/adbkey", "test only");
  if (mode !== "missing-key") writeFileSync(".android/adbkey.pub", "test only");
} else if (binary === "emulator") {
  assert.ok(existsSync(".android/adbkey.pub"));
  writeFileSync(".emulator_console_auth_token", "test only");
  assert.equal(args[args.indexOf("-port") + 1], String(port));
  for (const flag of [
    "-wipe-data",
    "-no-snapshot-load",
    "-no-snapshot-save",
    "-no-window",
    "-accel",
  ])
    assert.ok(args.includes(flag));
  if (mode === "early") {
    for (let i = 0; i < 20; i++) {
      console.error("x".repeat(10000));
      await Bun.sleep(5);
    }
    console.error("failed before adbd");
    process.exitCode = 1;
  } else {
    listen(port);
    listen(port + 1);
  }
} else if (args[0] === "-L") {
  assert.ok(existsSync(".android/adbkey"));
  assert.deepEqual(args, [
    "-L",
    "tcp:" + server,
    "--one-device",
    serial,
    "server",
    "nodaemon",
  ]);
  listen(Number(server));
} else {
  assert.deepEqual(args.slice(0, 6), [
    "-H",
    "127.0.0.1",
    "-P",
    server,
    "-s",
    serial,
  ]);
  const [, , , , , , command, cmd] = args;
  appendFileSync("commands.log", args.slice(6).join(" ") + "\n");
  if (command === "connect") assert.equal(cmd, `emu:${port},${port + 1}`);
  else if (command === "reboot") writeFileSync("reboot", "");
  else if (command === "exec-out")
    process.stdout.write(
      Buffer.from("89504e470d0a1a0a49454e4400000000", "hex"),
    );
  else if (command === "emu") {
    if (args.includes("load")) {
      assert.equal(args.at(-1), "clean");
      assert.ok(existsSync("marked"));
      writeFileSync("restored", "");
      if (mode === "reject-load") {
        console.log("KO: invalid");
        process.exit(0);
      }
    }
    console.log(args.at(-1) === "list" ? "1 clean 10M" : "OK");
  } else if (cmd.startsWith("cd /data/local/tmp && set -C")) {
    writeFileSync("marked", "");
    console.log("changed");
  } else if (cmd.startsWith("cd /data/local/tmp && test -r")) {
    assert.ok(existsSync("restored"));
    const marker =
      mode === "stale-marker" || (mode === "disk-only" && existsSync("reboot"))
        ? "present"
        : "absent";
    if (existsSync("reboot")) console.log(marker);
    else
      console.log(
        `01234567-89ab-cdef-0123-4567890123${cold.at(-1)}0\n455\n1\nEnforcing\n${marker}`,
      );
  } else if (command === "logcat") {
    if (args.slice(6).includes("-s"))
      console.log("Example error\nsecret=should-be-omitted");
  } else if (cmd.startsWith("logcat -d -b crash")) {
    assert.ok(cmd.includes("-m 1 -e"));
    const buffer = ["Fatal signal 6", ...Array(85).fill("frame")];
    if (mode === "crash")
      console.log(buffer.filter((v) => v.includes("Fatal signal")).join("\n"));
  } else if (cmd.startsWith("getprop sys.boot_completed")) {
    const step = existsSync("reboot") && mode !== "stale" ? "1" : "0";
    console.log(`1\n01234567-89ab-cdef-0123-4567890123${cold.at(-1)}${step}`);
  } else if (
    cmd.startsWith("dumpsys window") &&
    lineage &&
    !existsSync("focus") &&
    !existsSync("reboot")
  ) {
    if (mode === "busy-wizard" || !existsSync("welcome")) {
      writeFileSync("welcome", "");
      console.log(
        "mCurrentFocus=Window{abc u0 org.lineageos.setupwizard/.network.BluetoothSetupActivity}",
      );
    } else {
      writeFileSync(
        "welcome-count",
        existsSync("welcome-count") ? "ready" : "first",
      );
      console.log(
        "mCurrentFocus=Window{abc u0 org.lineageos.setupwizard/.WelcomeActivity}",
      );
    }
  } else if (cmd === "pm disable-user --user 0 org.lineageos.setupwizard") {
    assert.equal(readFileSync("welcome-count", "utf8"), "ready");
    console.log("Package org.lineageos.setupwizard new state: disabled-user");
  } else if (cmd === "pm list packages -d --user 0 org.lineageos.setupwizard") {
    assert.ok(existsSync("reboot"));
    if (mode !== "lost-provision")
      console.log("package:org.lineageos.setupwizard");
  } else if (cmd === "getprop") {
    const name = lineage ? "lineage_sdk_phone_x86_64" : "sdk_phone64_x86_64";
    console.log(`[ro.build.fingerprint]: [test/${name}/emu64x:17/id/${mode === "wrong" ? 2 : 1}:userdebug/test-keys]
[ro.product.name]: [${name}]
[ro.product.cpu.abi]: [x86_64]
[ro.lineage.build.version]: [${lineage ? "24.0" : ""}]
[ro.build.type]: [userdebug]
[ro.build.version.sdk]: [37]
[ro.boot.qemu]: [1]`);
  } else if (cmd === "getenforce")
    console.log(mode === "lax" ? "Permissive" : "Enforcing");
  else if (cmd === "pidof system_server") console.log("455");
  else if (cmd.startsWith("cmd package") || cmd.startsWith("am start")) {
    if (
      mode === "transient-wizard" &&
      existsSync("reboot") &&
      !existsSync("settled") &&
      cmd.includes("HOME")
    ) {
      assert.ok(cmd.startsWith("cmd package"));
      writeFileSync("settled", "");
      console.log("org.lineageos.setupwizard/.Main");
      process.exit(0);
    }
    const pkg = cmd.includes("HOME")
      ? mode === "wizard"
        ? "org.lineageos.setupwizard"
        : "com.android.launcher3"
      : cmd.includes("SETTINGS")
        ? "com.android.settings"
        : "org.lineageos.jelly";
    if (cmd.startsWith("am start")) {
      if (cmd.includes("BROWSABLE")) {
        const target = new URL(cmd.split(" ").at(-1)!);
        assert.equal(target.hostname, "10.0.2.2");
        target.hostname = "127.0.0.1";
        await fetch(target);
      }
      writeFileSync("focus", pkg);
      console.log("Status: ok");
    } else if (mode === "stock" && cmd.includes("BROWSABLE"))
      console.log("No activity found");
    else console.log(pkg + "/.Main");
  } else if (cmd.startsWith("dumpsys"))
    console.log(
      "mCurrentFocus=Window{abc u0 " +
        readFileSync("focus", "utf8") +
        "/.Main}",
    );
  else if (cmd.startsWith("printf")) {
    const path = cmd.match(/GET (\/[^ ]+)/)![1];
    const url = "http://127.0.0.1:" + cmd.split(" ").at(-1) + path;
    console.log(await (await fetch(url)).text());
  } else assert.match(cmd, /^(wm |input |settings |pm disable-user )/);
}
