import type { RecordStep } from "./live-t3";

type Shell = (line: string, ms?: number) => Promise<string>;
type Origin = "home" | "settings" | "parcel";

const stageCommand =
  "content call --uri content://org.jesusos.assistant.linked --user 0 --method visual_stage";

// Only report known stage names. Never retain a raw provider response.
export async function captureStage(sh: Shell) {
  const result = await sh(stageCommand);
  return /^Result: Bundle\[\{data=(gesture|callbacks|context|foreground|activity|screenshot|unavailable|identity|ready)\}\]$/.exec(
    result,
  )?.[1];
}

// The protected parcel and the instrumentation share a process. Restarting it
// here would remove the very activity to which the prompt must return.
export async function checkTextPrompt(
  sh: Shell,
  record: RecordStep,
  origin: Origin,
) {
  const phase = "prompt_" + origin;
  const lines = (
    await sh(
      "am instrument -w -r --user 0 " +
        (origin === "parcel" ? "--no-restart " : "") +
        "-e phase " +
        phase +
        " org.jesusos.jellyselectiontests/.T3Tests",
      45000,
    )
  ).split(/\r?\n/);
  if (
    !lines.includes("INSTRUMENTATION_RESULT: result=PASS") ||
    !lines.includes("INSTRUMENTATION_RESULT: passed=" + phase) ||
    lines.at(-1) !== "INSTRUMENTATION_CODE: -1"
  )
    throw Error("Text prompt or dismissal failed over " + origin);

  const stage = await captureStage(sh);
  if (
    origin === "parcel"
      ? !stage ||
        !["activity", "unavailable", "context", "foreground"].includes(stage)
      : stage !== "gesture"
  )
    throw Error("Unexpected capture stage over " + origin);
  record("Text prompt dismissed", { origin, stage });
}
