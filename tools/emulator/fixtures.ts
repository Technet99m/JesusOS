import { join, resolve } from "node:path";

const cases = "form,preview,shade,cancel,approval,retry,assistant";

// These two fixture runners emit only the case list, result and final code.
// A second bundle or an earlier abort must not be masked by a later success.
export function fixturePassed(lines: string[], expected: string) {
  const records = lines.filter((line) => line.startsWith("INSTRUMENTATION_"));
  return (
    records.length === 3 &&
    lines.at(-1) === "INSTRUMENTATION_CODE: -1" &&
    records.includes("INSTRUMENTATION_RESULT: result=PASS") &&
    records.includes("INSTRUMENTATION_RESULT: passed=" + expected)
  );
}

// Called only after verifying the disposable emulator's identity and reboot.
export async function testFixtures(
  dir: string,
  command: (args: string[], ms?: number) => Promise<string>,
  record: (step: string, data?: object) => void,
) {
  const files = ["Assistant", "TestTarget", "FixtureTests"].map((name) =>
    join(resolve(dir), name + ".apk"),
  );
  for (const path of files) {
    if (!(await Bun.file(path).exists()))
      throw Error("Incomplete fixture APK directory");
  }
  for (const path of files) {
    const result = await command(["install", "-t", path], 60_000);
    if (!/^Success\r?$/m.test(result)) throw Error("Fixture install failed");
  }
  const output = await command(
    ["shell", "am instrument -w -r org.jesusos.fixturetests/.FixtureTests"],
    150_000,
  );
  // Never echo arbitrary instrumentation output, even when tests fail.
  const lines = output.split(/\r?\n/);
  if (!fixturePassed(lines, cases)) {
    const stage = [
      ...cases.split(","),
      "setup",
      "shade_open",
      "shade_covered",
      "shade_return",
      "shade_preview",
      "approval_button",
      "approval_receipt",
      "approval_close",
      "assistant_stop",
      "assistant_second_local",
      "assistant_linked_simulation",
      "assistant_retry",
      "assistant_linked_draft",
      "assistant_linked_offline",
      "assistant_linked_retry",
      "assistant_linked_restart",
      "assistant_linked_cancel",
      "assistant_reopen",
    ].find((name) => lines.includes("INSTRUMENTATION_RESULT: failed=" + name));
    const runner = output.match(
      /^INSTRUMENTATION_RESULT: runner_line=(\d{1,4})\r?$/m,
    )?.[1];
    const line = output.match(
      /^INSTRUMENTATION_RESULT: assist_line=(\d{1,4})\r?$/m,
    )?.[1];
    throw Error(
      "Fixture instrumentation failed at " +
        (stage ?? "unknown stage") +
        (line
          ? " (AssistTest line " + line + ", driver " + (runner ?? "?") + ")"
          : runner
            ? " (driver " + runner + ")"
            : ""),
    );
  }
  record("fixture tests", { passed: cases.split(",") });
}
