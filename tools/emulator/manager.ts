import { join } from "node:path";

// This suite never starts a VPN or needs the rooted guest bridge.
export async function testManager(
  dir: string,
  command: (args: string[], ms?: number) => Promise<string>,
  record: (step: string, data: object) => void,
) {
  for (const name of ["Manager", "ManagerTests"]) {
    const result = await command(
      ["install", "-t", join(dir, name + ".apk")],
      60_000,
    );
    if (!/^Success$/m.test(result)) throw Error(name + " installation failed");
  }
  const output = await command(
    ["shell", "am instrument -w -r org.jesusos.wgmanagertests/.ManagerTests"],
    120_000,
  );
  const cases = "invalid,review,save,independent,conflict,restore,remove";
  const lines = output.split(/\r?\n/);
  const field = (key: string) => {
    const prefix = "INSTRUMENTATION_RESULT: " + key + "=";
    const values = lines.filter((line) => line.startsWith(prefix));
    return values.length === 1 ? values[0].slice(prefix.length) : "";
  };
  if (
    lines.at(-1) !== "INSTRUMENTATION_CODE: -1" ||
    lines.some(
      (line) =>
        line.startsWith("INSTRUMENTATION_FAILED") ||
        line.startsWith("INSTRUMENTATION_RESULT: failed="),
    ) ||
    field("result") !== "PASS" ||
    field("passed") !== cases
  ) {
    const stage = field("failed"),
      line = field("line");
    throw Error(
      "Profile manager failed at " +
        (/^[a-z_]{1,36}$/.test(stage) ? stage : "unknown") +
        (/^\d{1,5}$/.test(line) ? " line " + line : ""),
    );
  }
  record("WireGuard profile manager", {
    backend: "simulated",
    passed: cases.split(","),
  });
}
