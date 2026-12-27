import { join } from "node:path";

// Install normally. Giving the caller explicit package visibility would
// invalidate the discovery check before the Android selection menu opens.
export async function testSelectionMenu(
  dir: string,
  command: (args: string[], ms?: number) => Promise<string>,
  record: (step: string, data: object) => void,
) {
  const control = await command([
    "shell",
    "pm path --user 0 com.android.calculator2",
  ]);
  const visibility = await command([
    "shell",
    "dumpsys package queries | grep -m 1 'system apps queryable:' || true",
  ]);
  if (
    control !== "package:/product/app/ExactCalculator/ExactCalculator.apk" ||
    visibility.trim() !== "system apps queryable: false"
  )
    throw Error("Selection menu visibility control unavailable");
  const installed = await command(
    ["install", "-t", "--user", "0", join(dir, "SelectionMenuTests.apk")],
    60000,
  );
  if (!/^Success$/m.test(installed))
    throw Error("Selection menu caller installation failed");
  const output = await command(
    [
      "shell",
      "am instrument -w -r --user 0 org.jesusos.selectionmenutests/.SelectionMenuTests",
    ],
    75000,
  );
  const lines = output.split(/\r?\n/);
  const field = (name: string) => {
    const prefix = "INSTRUMENTATION_RESULT: " + name + "=";
    const matches = lines.filter((line) => line.startsWith(prefix));
    return matches.length === 1 ? matches[0].slice(prefix.length) : "";
  };
  const cases = "discovery,menu,preview,discard,unchanged";
  if (
    lines.at(-1) !== "INSTRUMENTATION_CODE: -1" ||
    lines
      .slice(0, -1)
      .some((line) =>
        /^INSTRUMENTATION_(CODE|FAILED|RESULT: failed=)/.test(line),
      ) ||
    field("result") !== "PASS" ||
    field("passed") !== cases
  ) {
    const stage = field("failed"),
      line = field("line");
    const known = ["setup", "launch", "select", ...cases.split(",")];
    throw Error(
      "Selection menu failed at " +
        (known.includes(stage) ? stage : "unknown") +
        (/^\d{1,5}$/.test(line) ? " line " + line : ""),
    );
  }
  record("Android selection menu", { passed: cases.split(",") });
}
