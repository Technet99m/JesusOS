import { expect, test } from "bun:test";
import { testManager } from "./manager";

test("require both test packages and complete simulated manager results", async () => {
  const pass = [
    "INSTRUMENTATION_RESULT: result=PASS",
    "INSTRUMENTATION_RESULT: passed=invalid,review,save,independent,conflict,restore,remove",
    "INSTRUMENTATION_CODE: -1",
  ].join("\r\n");
  const seen: string[][] = [],
    events: object[] = [];
  const run = (report: string) =>
    testManager(
      "/private",
      async (args) => {
        seen.push(args);
        return args[0] === "install" ? "Success" : report;
      },
      (_, event) => events.push(event),
    );
  await run(pass);
  expect(seen).toEqual([
    ["install", "-t", "/private/Manager.apk"],
    ["install", "-t", "/private/ManagerTests.apk"],
    ["shell", "am instrument -w -r org.jesusos.wgmanagertests/.ManagerTests"],
  ]);
  expect(events[0]).toMatchObject({ backend: "simulated" });
  for (const invalid of [
    pass.replace("save,", ""),
    pass.replace("-1", "0"),
    "INSTRUMENTATION_RESULT: result=FAIL\n" + pass,
    "INSTRUMENTATION_FAILED: test\n" + pass,
  ])
    await expect(run(invalid)).rejects.toThrow("Profile manager failed");
  await expect(
    run(
      "INSTRUMENTATION_RESULT: failed=save\nINSTRUMENTATION_RESULT: line=77\nprivate data",
    ),
  ).rejects.toThrow(/^Profile manager failed at save line 77$/);
  expect(events).toHaveLength(1);
});
