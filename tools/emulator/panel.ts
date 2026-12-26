import { join } from "node:path";
import { testAssistRole } from "./assist-role";

type Command = (args: string[], ms?: number) => Promise<string>;
type RecordStep = (step: string, data?: object) => void;
const pkg = "org.jesusos.assistant";

export async function testPanel(
  dir: string,
  lineage: boolean,
  phase: "before" | "after",
  command: Command,
  record: RecordStep,
  power = false,
) {
  async function install(name: string) {
    const result = await command(
      ["install", "-t", join(dir, name + ".apk")],
      60000,
    );
    if (!/^Success$/m.test(result)) throw Error(name + " installation failed");
  }
  if (phase === "before") {
    if (!lineage) await install("JesusAssistant");
    await install("PanelTests");
  }
  const path = await command(["shell", "pm path --user 0 " + pkg]);
  const installed = lineage
    ? /^package:\/(system|system_ext|product)\/(?:app|priv-app)\/JesusAssistant\/JesusAssistant\.apk$/
    : /^package:\/data\/app\/[^\r\n]+\/base\.apk$/;
  if (!installed.test(path))
    throw Error("Unexpected assistant install location");
  record("assistant location", {
    phase,
    source: lineage ? "system image" : "stock sideload",
  });
  if (phase === "before") await testAssistRole(command, record, "panel", power);
  const checks =
    phase === "before"
      ? (["before"] as const)
      : (["after", "share", "selection"] as const);
  for (const stage of checks) {
    const output = await command(
      [
        "shell",
        "am instrument -w -r -e phase " +
          stage +
          " org.jesusos.paneltests/.PanelTests",
      ],
      120000,
    );
    panelResult(output, stage, record);
  }
}

export function panelResult(
  output: string,
  phase: "before" | "after" | "share" | "selection",
  record: RecordStep,
) {
  const cases = {
    before: "offline,stop,retry,threads,cancel,approve,pending",
    after: "reboot,drafts,history,no_replay",
    share: "resolve,reject,discard,leave,confirm,isolated",
    selection: "resolve,reject,discard,leave,confirm,result,isolated",
  }[phase];
  const label =
    phase === "share" || phase === "selection" ? phase : phase + " reboot";
  const lines = output.split(/\r?\n/);
  const prefix = "INSTRUMENTATION_RESULT: ";
  if (
    lines.at(-1) !== "INSTRUMENTATION_CODE: -1" ||
    !["result=PASS", "phase=" + phase, "passed=" + cases].every(
      (v) =>
        lines.filter((line) => line.startsWith(prefix + v.split("=")[0] + "="))
          .length === 1 && lines.includes(prefix + v),
    ) ||
    lines
      .slice(0, -1)
      .some((line) => line.startsWith("INSTRUMENTATION_CODE:")) ||
    lines.some(
      (v) =>
        v.startsWith("INSTRUMENTATION_FAILED") ||
        v.startsWith(prefix + "failed="),
    )
  ) {
    const stage = output.match(
      /^INSTRUMENTATION_RESULT: failed=([a-z_]{1,35})\r?$/m,
    )?.[1];
    throw Error("Panel " + label + " failed at " + (stage ?? "unknown stage"));
  }
  record("local panel " + label, { passed: cases.split(",") });
}
