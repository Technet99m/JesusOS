import { expect, test } from "bun:test";
import { testSelectionMenu } from "./selection-menu";
const control = ["shell", "pm path --user 0 com.android.calculator2"];
const visibility = [
  "shell",
  "dumpsys package queries | grep -m 1 'system apps queryable:' || true",
];
function reply(args: string[], result: string) {
  if (args[1] === control[1])
    return "package:/product/app/ExactCalculator/ExactCalculator.apk";
  if (args[1] === visibility[1]) return "system apps queryable: false";
  return args[0] === "install" ? "Success" : result;
}
const cases = "discovery,menu,preview,discard,unchanged";
const pass = [
  "INSTRUMENTATION_RESULT: result=PASS",
  "INSTRUMENTATION_RESULT: passed=" + cases,
  "INSTRUMENTATION_CODE: -1",
].join("\n");
test("exercise selection from a caller installed without extra visibility", async () => {
  const commands: string[][] = [];
  const events: unknown[] = [];
  await testSelectionMenu(
    "/suite",
    async (args) => {
      commands.push(args);
      return reply(args, pass);
    },
    (...event) => events.push(event),
  );
  expect(commands).toEqual([
    control,
    visibility,
    ["install", "-t", "--user", "0", "/suite/SelectionMenuTests.apk"],
    [
      "shell",
      "am instrument -w -r --user 0 org.jesusos.selectionmenutests/.SelectionMenuTests",
    ],
  ]);
  expect(events).toEqual([
    ["Android selection menu", { passed: cases.split(",") }],
  ]);
});
test("reject partial and inconsistent selection evidence and omit arbitrary messages", async () => {
  for (const result of [
    pass.replace("menu,", ""),
    pass.replace("unchanged", "discard"),
    "INSTRUMENTATION_FAILED: failure\n" + pass,
    "INSTRUMENTATION_RESULT: result=FAIL\n" + pass,
    "INSTRUMENTATION_RESULT: failed=sensitive\n" + pass,
    "INSTRUMENTATION_CODE: 0\n" + pass,
    pass + "\ntrailing",
  ])
    await expect(
      testSelectionMenu(
        "/suite",
        async (args) => reply(args, result),
        () => {},
      ),
    ).rejects.toThrow(/^Selection menu failed at unknown$/);
});

test("refuse a missing or globally visible negative control before installing", async () => {
  for (const fault of [control, visibility]) {
    const command = async (args: string[]) => {
      expect(args[0]).toBe("shell");
      return args[1] === fault[1] ? "" : reply(args, pass);
    };
    await expect(
      testSelectionMenu("/suite", command, () => {}),
    ).rejects.toThrow("visibility control");
  }
});
