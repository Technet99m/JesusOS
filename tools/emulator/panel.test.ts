import { expect, test } from "bun:test";
import { testPanel, panelResult } from "./panel";
test("require persistent state and a new boot before accepting panel results", async () => {
  const events: string[] = [];
  const report = (step: string) => events.push(step);
  const out = [
    "INSTRUMENTATION_RESULT: result=PASS",
    "INSTRUMENTATION_RESULT: phase=after",
    "INSTRUMENTATION_RESULT: passed=reboot,drafts,history,no_replay,paired,omitted",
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

for (const [phase, previous, marker] of [
  [
    "before",
    "offline,stop,retry,threads,cancel,approve,pending,quoted",
    "source",
  ],
  ["after", "reboot,drafts,history,no_replay,paired", "omitted"],
  ["share", "resolve,reject,discard,leave,confirm,isolated", "readonly"],
  [
    "selection",
    "resolve,reject,discard,leave,confirm,result,isolated",
    "instruction",
  ],
] as const) {
  test(`require ${marker} in the ${phase} panel result`, () => {
    const output = (cases: string) =>
      [
        "INSTRUMENTATION_RESULT: result=PASS",
        "INSTRUMENTATION_RESULT: phase=" + phase,
        "INSTRUMENTATION_RESULT: passed=" + cases,
        "INSTRUMENTATION_CODE: -1",
      ].join("\n");
    const events: unknown[] = [];
    const record = (_: string, data?: object) => events.push(data);
    expect(() => panelResult(output(previous), phase, record)).toThrow(
      "Panel " + phase,
    );
    const complete = previous + "," + marker;
    panelResult(output(complete), phase, record);
    expect(events).toEqual([{ passed: complete.split(",") }]);
  });
}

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
        ? "resolve,reject,discard,leave,confirm,result,isolated,instruction"
        : share
          ? "resolve,reject,discard,leave,confirm,isolated,readonly"
          : "reboot,drafts,history,no_replay,paired,omitted";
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
    "INSTRUMENTATION_RESULT: passed=resolve,reject,discard,leave,confirm,result,isolated,instruction",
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

test("exercise interrupted consent without configuring Assist or installing the panel", async () => {
  const commands: string[][] = [];
  const events: unknown[] = [];
  const cases = "offline,shade,home,rotate,lock,share,selection,isolated";
  const pass = [
    "INSTRUMENTATION_RESULT: result=PASS",
    "INSTRUMENTATION_RESULT: phase=interrupt",
    "INSTRUMENTATION_RESULT: passed=" + cases,
    "INSTRUMENTATION_CODE: -1",
  ].join("\n");
  const command = async (args: string[]) => {
    commands.push(args);
    if (args[0] === "install") return "Success";
    if (args[1].startsWith("pm path"))
      return "package:/product/app/JesusAssistant/JesusAssistant.apk";
    return pass;
  };
  const record = (...event: unknown[]) => events.push(event);
  await expect(
    testPanel("/suite", false, "interrupt", command, record),
  ).rejects.toThrow("built-in");
  await expect(
    testPanel("/suite", true, "interrupt", command, record, true),
  ).rejects.toThrow("alone");
  await testPanel("/suite", true, "interrupt", command, record);
  expect(commands).toEqual([
    ["install", "-t", "/suite/PanelTests.apk"],
    ["shell", "pm path --user 0 org.jesusos.assistant"],
    [
      "shell",
      "am instrument -w -r -e phase interrupt org.jesusos.paneltests/.PanelTests",
    ],
  ]);
  for (const invalid of [
    ...cases.split(",").map((name) => pass.replace(name, "")),
    pass.replace("phase=interrupt", "phase=before"),
    pass.replace("result=PASS", "result=FAIL"),
    pass.replace("CODE: -1", "CODE: 0"),
    "INSTRUMENTATION_RESULT: failed=lock\n" + pass,
    "INSTRUMENTATION_ABORTED: interrupted\n" + pass,
    "INSTRUMENTATION_RESULT: restored=false\n" + pass,
    "INSTRUMENTATION_RESULT: phase=interrupt\n" + pass,
  ])
    expect(() => panelResult(invalid, "interrupt", record)).toThrow(
      "Panel interrupt failed",
    );
  expect(events).toEqual([
    ["assistant location", { phase: "interrupt", source: "system image" }],
    ["local panel interrupt", { passed: cases.split(",") }],
  ]);
});

test("report interruption cleanup without forwarding exception text", () => {
  const failed = [
    "INSTRUMENTATION_RESULT: result=FAIL",
    "INSTRUMENTATION_RESULT: phase=interrupt",
    "INSTRUMENTATION_RESULT: failed=pending_home_leave",
    "INSTRUMENTATION_RESULT: line=123",
    "INSTRUMENTATION_RESULT: restored=true",
    "INSTRUMENTATION_RESULT: stream=private",
    "INSTRUMENTATION_CODE: 0",
  ].join("\n");
  for (const restore of [true, false]) {
    const output = failed.replace("restored=true", "restored=" + restore);
    expect(() => panelResult(output, "interrupt", () => {})).toThrow(
      restore
        ? /^Panel interrupt failed at pending_home_leave line 123 \(restored\)$/
        : /^Panel interrupt failed at pending_home_leave line 123 \(restoration unconfirmed\)$/,
    );
  }
});
