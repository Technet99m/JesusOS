import { join } from "node:path";

const cases =
  "page,first_menu,first_preview,first_discard,second_menu,second_preview,second_discard,returned";

function checkMarker(marker: string) {
  if (typeof marker !== "string" || !/^ThreadCheck[0-9a-f]{12}$/.test(marker))
    throw Error("Invalid Jelly selection marker");
}

// Keep each comment's accessible text bounds tight around the long-press target.
export function jellyPage(marker: string): string {
  checkMarker(marker);
  return `<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Comments</title>
<style>
body { margin: 24px 0; text-align: center; font: 16px/1.3 sans-serif; }
article { width: max-content; margin: 72px auto 0; font-size: 24px; }
</style>
</head>
<body>
<header>${marker}</header>
<article>Riverstone</article>
<article>Amberleaf</article>
</body>
</html>`;
}

export async function testJellySelection(
  dir: string,
  marker: string,
  command: (args: string[], ms?: number) => Promise<string>,
  record: (step: string, data: object) => void,
) {
  checkMarker(marker);
  async function run(args: string[], ms: number) {
    try {
      return await command(args, ms);
    } catch {
      throw Error("Jelly selection command failed");
    }
  }
  for (const [pkg, app] of [
    ["org.lineageos.jelly", "Jelly"],
    ["org.jesusos.assistant", "JesusAssistant"],
  ]) {
    const location = await run(["shell", "pm path --user 0 " + pkg], 5000);
    if (location !== `package:/product/app/${app}/${app}.apk`)
      throw Error("Unexpected system app location for " + app);
  }
  const installed = await run(
    ["install", "-t", "--user", "0", join(dir, "JellySelectionTests.apk")],
    60000,
  );
  if (installed.split(/\r?\n/).at(-1) !== "Success")
    throw Error("Jelly selection installation failed");
  const output = await run(
    [
      "shell",
      `am instrument -w -r --user 0 -e marker ${marker} org.jesusos.jellyselectiontests/.JellySelectionTests`,
    ],
    120000,
  );
  const lines = output.split(/\r?\n/);
  const code = lines.pop();
  // Bundle fields can arrive in any order. Require exactly the expected set.
  function field(name: string) {
    const prefix = "INSTRUMENTATION_RESULT: " + name + "=";
    return lines.find((line) => line.startsWith(prefix))?.slice(prefix.length);
  }
  if (
    code === "INSTRUMENTATION_CODE: -1" &&
    lines.length === 2 &&
    field("result") === "PASS" &&
    field("passed") === cases
  ) {
    record("Jelly selection", { passed: cases.split(",") });
    return;
  }
  const stage = field("failed");
  const line = field("line");
  const known = ["setup", "first_select", "second_select", ...cases.split(",")];
  if (
    code === "INSTRUMENTATION_CODE: 0" &&
    lines.length === 3 &&
    field("result") === "FAIL" &&
    stage &&
    known.includes(stage) &&
    line &&
    /^\d{1,5}$/.test(line)
  )
    throw Error(`Jelly selection failed at ${stage} line ${line}`);
  throw Error("Invalid Jelly selection result");
}
