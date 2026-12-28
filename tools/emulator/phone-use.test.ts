import { expect, test } from "bun:test";
import { testPhoneUse } from "./phone-use";

const contract =
  "access,complete,deny,back,stop,takeover,rotation,half_turn,home,shade,confirm_home,confirm_shade,approved_home,approved_shade,approved_stop,approved_back,notification_stop,draft,lock,confirm_lock,approved_lock";
const pass = [
  "INSTRUMENTATION_RESULT: passed=" + contract,
  "INSTRUMENTATION_RESULT: result=PASS",
  "INSTRUMENTATION_CODE: -1",
].join("\r\n");

test("Phone Use requires all interruptions and installs only missing test packages", async () => {
  const installed: string[] = [];
  const events: string[] = [];
  let result = pass;
  const run = (present: boolean) =>
    testPhoneUse(
      "/fixtures",
      async (args, timeout) => {
        if (args[0] === "install") {
          expect(args[1]).toBe("-t");
          installed.push(args[2]);
          return "Success";
        }
        expect(args).toEqual([
          "shell",
          "am instrument -w -r org.jesusos.phoneusetests/.PhoneUseTests",
        ]);
        expect(timeout).toBe(420000);
        return result;
      },
      (step) => events.push(step),
      present,
    );
  await run(false);
  expect(installed).toEqual([
    "/fixtures/TestTarget.apk",
    "/fixtures/PhoneUse.apk",
    "/fixtures/PhoneUseTests.apk",
  ]);
  installed.length = 0;
  result = pass.replace(",approved_lock", "");
  await expect(run(true)).rejects.toThrow("unknown stage");
  expect(installed).toEqual([
    "/fixtures/PhoneUse.apk",
    "/fixtures/PhoneUseTests.apk",
  ]);
  result =
    "INSTRUMENTATION_RESULT: failed=confirm_lock_keyguard\nINSTRUMENTATION_RESULT: ended=left\nprivate report text";
  await expect(run(true)).rejects.toThrow(
    /^Phone Use test failed at confirm_lock_keyguard \(last result left\)$/,
  );
  for (const malformed of [
    pass.replace(",confirm_shade", ""),
    pass.replace(",approved_shade", ""),
    "INSTRUMENTATION_RESULT: result=PASS\n" + pass,
    "INSTRUMENTATION_RESULT: passed=partial\n" + pass,
    "INSTRUMENTATION_ABORTED: private\n" + pass,
    "INSTRUMENTATION_CODE: 0\n" + pass,
  ]) {
    result = malformed;
    await expect(run(true)).rejects.toThrow("unknown stage");
  }
  result = "INSTRUMENTATION_RESULT: result=FAIL\n" + pass;
  await expect(run(true)).rejects.toThrow("unknown stage");
  expect(events).toEqual(["Phone Use fixture"]);
});
