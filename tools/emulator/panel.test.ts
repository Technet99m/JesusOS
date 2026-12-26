import { expect, test } from "bun:test";
import { testPanel, panelResult } from "./panel";
test("require persistent state and a new boot before accepting panel results", async () => {
  const events: string[] = [];
  const report = (step: string) => events.push(step);
  const out = [
    "INSTRUMENTATION_RESULT: result=PASS",
    "INSTRUMENTATION_RESULT: phase=after",
    "INSTRUMENTATION_RESULT: passed=reboot,drafts,history,no_replay",
    "INSTRUMENTATION_CODE: -1",
  ].join("\n");
  panelResult(out, "after", report);
  expect(() => panelResult(out, "before", report)).toThrow();
  expect(() =>
    panelResult(out.replace(",no_replay", ""), "after", report),
  ).toThrow();
  expect(() =>
    panelResult("INSTRUMENTATION_RESULT: result=FAIL\n" + out, "after", report),
  ).toThrow();
  expect(events).toEqual(["local panel after reboot"]);
  const commands: string[][] = [];
  await expect(
    testPanel(
      "fixtures",
      true,
      "after",
      async (args) => {
        commands.push(args);
        return "package:/data/app/other/base.apk";
      },
      report,
    ),
  ).rejects.toThrow("install location");
  expect(commands).toEqual([
    ["shell", "pm path --user 0 org.jesusos.assistant"],
  ]);
});

test("require a separate consent and draft isolation phase after reboot", async () => {
  const events: string[] = [];
  await testPanel(
    "fixtures",
    true,
    "after",
    async ([, cmd]) => {
      if (cmd.startsWith("pm path"))
        return "package:/product/app/JesusAssistant/JesusAssistant.apk";
      const share = cmd.includes("phase share ");
      const selection = cmd.includes("phase selection ");
      const cases = selection
        ? "resolve,reject,discard,leave,confirm,result,isolated"
        : share
          ? "resolve,reject,discard,leave,confirm,isolated"
          : "reboot,drafts,history,no_replay";
      return [
        "INSTRUMENTATION_RESULT: result=PASS",
        "INSTRUMENTATION_RESULT: phase=" +
          (selection ? "selection" : share ? "share" : "after"),
        "INSTRUMENTATION_RESULT: passed=" + cases,
        "INSTRUMENTATION_CODE: -1",
      ].join("\n");
    },
    (step) => events.push(step),
  );
  expect(events).toEqual([
    "assistant location",
    "local panel after reboot",
    "local panel share",
    "local panel selection",
  ]);
});

test("selection requires a single result and proof the caller received no data", () => {
  const report = [
    "INSTRUMENTATION_RESULT: result=PASS",
    "INSTRUMENTATION_RESULT: phase=selection",
    "INSTRUMENTATION_RESULT: passed=resolve,reject,discard,leave,confirm,result,isolated",
    "INSTRUMENTATION_CODE: -1",
  ].join("\n");
  for (const invalid of [
    report.replace(",result,", ","),
    "INSTRUMENTATION_RESULT: phase=share\n" + report,
    "INSTRUMENTATION_CODE: 0\n" + report,
    "INSTRUMENTATION_RESULT: failed=selection_result\n" + report,
  ])
    expect(() => panelResult(invalid, "selection", () => {})).toThrow(
      "Panel selection",
    );
});
