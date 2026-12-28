import { join } from "node:path";
import { testAssistRole } from "./assist-role";

type Command = (args: string[], ms?: number) => Promise<string>;
type RecordStep = (step: string, data?: object) => void;
const pkg = "org.jesusos.assistant";

export async function testPanel(
  dir: string,
  lineage: boolean,
  phase: "before" | "after" | "interrupt",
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
  if (phase === "interrupt" && (!lineage || power))
    throw Error("Interruptions require the built-in panel alone");
  if (phase !== "after") {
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
    phase === "after" ? (["after", "share", "selection"] as const) : [phase];
  for (const stage of checks) {
    const output = await command(
      [
        "shell",
        "am instrument -w -r -e phase " +
          stage +
          " org.jesusos.paneltests/.PanelTests",
      ],
      stage === "interrupt" ? 150000 : 120000,
    );
    panelResult(output, stage, record);
  }
}

export function panelResult(
  output: string,
  phase: "before" | "after" | "share" | "selection" | "interrupt",
  record: RecordStep,
) {
  const cases = {
    before: "offline,stop,retry,threads,cancel,approve,pending,quoted,source",
    after: "reboot,drafts,history,no_replay,paired,omitted",
    share: "resolve,reject,discard,leave,confirm,isolated,readonly",
    selection:
      "resolve,reject,discard,leave,confirm,result,isolated,instruction",
    interrupt: "offline,shade,home,rotate,lock,share,selection,isolated",
  }[phase];
  const label =
    phase === "before" || phase === "after" ? phase + " reboot" : phase;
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
        /^INSTRUMENTATION_(FAILED|ABORTED)/.test(v) ||
        v.startsWith(prefix + "restored=") ||
        v.startsWith(prefix + "failed="),
    )
  ) {
    const stage = output.match(
      /^INSTRUMENTATION_RESULT: failed=([a-z_]{1,35})\r?$/m,
    )?.[1];
    const line = output.match(
      /^INSTRUMENTATION_RESULT: line=([0-9]{1,5})\r?$/m,
    )?.[1];
    throw Error(
      "Panel " +
        label +
        " failed at " +
        (stage ?? "unknown stage") +
        (line ? " line " + line : "") +
        (phase === "interrupt"
          ? lines.includes(prefix + "restored=true")
            ? " (restored)"
            : " (restoration unconfirmed)"
          : ""),
    );
  }
  record("local panel " + label, { passed: cases.split(",") });
}
