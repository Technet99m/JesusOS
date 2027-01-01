import { expect, test } from "bun:test";
import { createHash } from "node:crypto";
import { readParcel, runPhoneTests, type ParcelAttempt } from "./phone-offline";

const attempt: ParcelAttempt = {
  taskId: "task-001",
  attemptId: "attempt-001",
  buildId: "failing",
  apkSha256: "a".repeat(64),
};
function sample(observed: "Pending" | "Delivered", extra: object = {}) {
  const digest = createHash("sha256")
    .update(
      [
        "parcel-evidence-v1",
        "package=org.jesusos.testparcel",
        "buildId=failing",
        "apkSha256=" + attempt.apkSha256,
        "scenario=track",
        "step=verify_status",
        "expected=Delivered",
        "observed=" + observed,
      ].join("\n"),
    )
    .digest("hex");
  const pass = observed === "Delivered";
  const report = {
    ...attempt,
    packageName: "org.jesusos.testparcel",
    scenario: "track",
    result: pass ? "pass" : "fail",
    failureCode: pass ? null : "STATUS_MISMATCH",
    evidenceDigests: [digest],
    ...extra,
  };
  return (
    [
      "expected=Delivered",
      "observed=" + observed,
      "failedStep=" + (pass ? "none" : "verify_status"),
      "report=" + JSON.stringify(report),
    ]
      .map((field) => "INSTRUMENTATION_RESULT: " + field + "\n")
      .join("") + "INSTRUMENTATION_CODE: -1"
  );
}

test("Parcel reports what the UI shows independently of the build label", () => {
  expect(readParcel(sample("Pending"), attempt).failureCode).toBe(
    "STATUS_MISMATCH",
  );
  expect(readParcel(sample("Delivered"), attempt).result).toBe("pass");
});
test("require an exact match to the attempt, installed APK, observation and allowed fields", () => {
  for (const extra of [
    { taskId: "other" },
    { attemptId: "stale" },
    { buildId: "fixed" },
    { packageName: "other" },
    { apkSha256: "b".repeat(64) },
    { result: "pass" },
    { evidenceDigests: ["0".repeat(64)] },
    { log: "private" },
    { threadId: "redirect" },
  ]) {
    expect(() => readParcel(sample("Pending", extra), attempt)).toThrow();
  }
});
test("incomplete instrumentation or inconsistent observations are infrastructure errors", () => {
  const output = sample("Pending");
  for (const bad of [
    output.replace("CODE: -1", "CODE: 0"),
    output.replace("observed=Pending", "observed=Ready"),
    output.replace("verify_status", "none"),
    "INSTRUMENTATION_RESULT: observed=Pending\n" + output,
    "INSTRUMENTATION_RESULT: failed=launch\n" + output,
    output + "\nINSTRUMENTATION_CODE: -1",
  ]) {
    expect(() => readParcel(bad, attempt)).toThrow();
  }
});
test("reject untrusted shell arguments and repeated attempts before reaching a device", async () => {
  let called = false;
  const command = async () => {
    called = true;
    return "";
  };
  for (const tests of [
    [attempt, attempt],
    [{ ...attempt, attemptId: "bad; id" }],
    [{ ...attempt, taskId: "bad\n" }],
    [{ ...attempt, apkSha256: "0" }],
  ]) {
    await expect(
      runPhoneTests("", "", command, () => {}, tests),
    ).rejects.toThrow();
  }
  expect(called).toBeFalse();
});

test("leave the integrated controller and debugging state intact on the wrong image", async () => {
  for (const tests of [[], [attempt]]) {
    const calls: string[][] = [];
    const command = async (args: string[]) => {
      calls.push(args);
      if (args[1]?.includes("boot_id"))
        return "boot 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1";
      return "package:/data/app/x==/base.apk=org.jesusos.phoneagenttests\npackage:/product/app/JesusPhoneAgent/JesusPhoneAgent.apk=org.jesusos.phoneagent";
    };
    await expect(
      runPhoneTests("", "boot", command, () => {}, tests),
    ).rejects.toThrow("without preinstalled Phone Use");
    expect(calls).toHaveLength(2);
    expect(calls[1]).toEqual([
      "shell",
      "pm list packages -f --user 0 org.jesusos.phoneagent",
    ]);
  }
});
