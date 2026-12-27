import { expect, test } from "bun:test";
import { checkLockResult, checkPhoneRuntime } from "./lock-driver";

test("lock result must be for this exact phase and contain no other results", () => {
  const pass = [
    "INSTRUMENTATION_RESULT: result=PASS",
    "INSTRUMENTATION_RESULT: passed=lock_cancel",
    "INSTRUMENTATION_CODE: -1",
  ].join("\r\n");
  checkLockResult("lock_cancel", pass);
  expect(() => checkLockResult("lock_unlock", pass)).toThrow("lock_unlock");
  expect(() => checkLockResult("lock_cancel", pass + "\n" + pass)).toThrow();
  const failure = [
    "INSTRUMENTATION_RESULT: failed=keypad",
    "INSTRUMENTATION_RESULT: line=41",
    "INSTRUMENTATION_RESULT: details=private text",
    "INSTRUMENTATION_CODE: 0",
  ].join("\n");
  expect(() => checkLockResult("lock_wrong", failure)).toThrow(
    /^Lock screen test failed at lock_wrong \(keypad\) line 41$/,
  );
});

test("preflight restores accessibility even on controller failure", async () => {
  const commands: string[] = [];
  const command = async ([, line]: string[]) => {
    commands.push(line);
    if (line.startsWith("cat /proc/"))
      return "boot 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1";
    if (line.startsWith("pm path"))
      return "package:/product/app/JesusPhoneAgent/JesusPhoneAgent.apk";
    if (line.includes("get secure")) return "null";
    if (line.startsWith("dumpsys accessibility")) return "1";
    if (line.startsWith("content call"))
      return "Bundle[{auth=true, model=true, runtime=true, controller=false}]";
    return "";
  };
  await expect(checkPhoneRuntime("boot", command, () => {})).rejects.toThrow(
    "Guest preflight failed",
  );
  expect(commands.filter((line) => line.includes("delete secure"))).toEqual([
    "settings --user 0 delete secure enabled_accessibility_services",
    "settings --user 0 delete secure accessibility_enabled",
  ]);
  expect(commands.some((line) => line.includes("login"))).toBe(false);
});
