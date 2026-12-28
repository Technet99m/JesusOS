import { expect, test } from "bun:test";
import { jellyPage, testJellySelection } from "./jelly-selection";

const marker = "ThreadCheck01ab2345cdef";
const steps =
  "page,first_menu,first_preview,first_discard,second_menu,second_preview,second_discard,returned,draft_menu,draft_preview,draft_confirm,instruction";
const restored = "restored,isolated,simulated_link";
const driverPath =
  "package:/data/app/~~abc-12_3==/org.jesusos.jellyselectiontests-def_456==/base.apk";
const pass = [
  "INSTRUMENTATION_RESULT: passed=" + steps,
  "INSTRUMENTATION_RESULT: result=PASS",
  "INSTRUMENTATION_CODE: -1",
].join("\n");
const reopen = pass.replace(steps, restored);
const fail = [
  "INSTRUMENTATION_RESULT: result=FAIL",
  "INSTRUMENTATION_RESULT: line=45",
  "INSTRUMENTATION_RESULT: failed=first_menu",
  "INSTRUMENTATION_CODE: 0",
].join("\n");

function fixture(
  output: string | Error,
  { install = "Success", replaced = "", driver = driverPath } = {},
) {
  const calls: unknown[] = [];
  const events: unknown[] = [];
  const run = (phase: "select" | "reopen" = "select", value = marker) =>
    testJellySelection(
      "/suite",
      value,
      async (args, ms) => {
        calls.push([args, ms]);
        if (args[1].startsWith("pm path ")) {
          if (args[1].endsWith("jellyselectiontests")) return driver;
          const app = args[1].endsWith("jelly") ? "Jelly" : "JesusAssistant";
          return app === replaced
            ? "package:/data/app/private/base.apk"
            : `package:/product/app/${app}/${app}.apk`;
        }
        if (args[0] === "install") return install;
        if (output instanceof Error) throw output;
        return output;
      },
      (...event) => events.push(event),
      phase,
    );
  return { run, calls, events };
}

test("Jelly renders two separate plain-text targets and a page marker", () => {
  const html = jellyPage(marker);
  expect(html).toContain('name="viewport" content="width=device-width');
  expect(
    html
      .match(/<body>(.*?)<\/body>/s)?.[1]
      ?.trim()
      .split("\n"),
  ).toEqual([
    `<header>${marker}</header>`,
    "<article>Riverstone</article>",
    "<article>Amberleaf</article>",
  ]);
  expect(html).not.toMatch(
    /<(script|link|a|img|input|iframe|form)\b|url\(|@import/i,
  );
});

test("reject invalid page and shell markers before installing anything", async () => {
  const { run, calls, events } = fixture(pass);
  for (const value of [
    "",
    marker.slice(0, -1),
    marker + "0",
    marker + "\n",
    marker.replace("a", "A"),
    marker.replace("f", "g"),
    marker + "; echo private",
    "<script>private</script>",
  ]) {
    expect(() => jellyPage(value)).toThrow(/^Invalid Jelly selection marker$/);
    await expect(run("select", value)).rejects.toThrow(
      /^Invalid Jelly selection marker$/,
    );
  }
  expect(calls).toEqual([]);
  expect(events).toEqual([]);
});

test("reject unknown phases before running shell commands", async () => {
  const { run, calls } = fixture(pass);
  await expect(run("reopen; echo private" as "reopen")).rejects.toThrow(
    /^Invalid Jelly selection phase$/,
  );
  expect(calls).toEqual([]);
});

test("bound installation and instrumentation to the user 0 test APK", async () => {
  const { run, calls, events } = fixture(pass.replaceAll("\n", "\r\n"), {
    install: "Performing Streamed Install\nSuccess",
  });
  await run();
  expect(calls).toEqual([
    [["shell", "pm path --user 0 org.lineageos.jelly"], 5000],
    [["shell", "pm path --user 0 org.jesusos.assistant"], 5000],
    [["install", "-t", "--user", "0", "/suite/JellySelectionTests.apk"], 60000],
    [
      [
        "shell",
        `am instrument -w -r --user 0 -e marker ${marker} -e phase select org.jesusos.jellyselectiontests/.JellySelectionTests`,
      ],
      120000,
    ],
  ]);
  expect(events).toEqual([["Jelly selection", { passed: steps.split(",") }]]);
});

test("reopen with the installed user 0 driver after reboot", async () => {
  const { run, calls, events } = fixture(reopen);
  await run("reopen");
  expect(calls).toEqual([
    [["shell", "pm path --user 0 org.lineageos.jelly"], 5000],
    [["shell", "pm path --user 0 org.jesusos.assistant"], 5000],
    [["shell", "pm path --user 0 org.jesusos.jellyselectiontests"], 5000],
    [
      [
        "shell",
        `am instrument -w -r --user 0 -e marker ${marker} -e phase reopen org.jesusos.jellyselectiontests/.JellySelectionTests`,
      ],
      120000,
    ],
  ]);
  expect(events).toEqual([
    [
      "Jelly draft restored",
      { passed: ["restored", "isolated", "simulated_link"] },
    ],
  ]);
});

test("reject replaced system apps on either boot", async () => {
  for (const phase of ["select", "reopen"] as const) {
    for (const app of ["JesusAssistant", "Jelly"]) {
      const { run, calls, events } = fixture(pass, { replaced: app });
      await expect(run(phase)).rejects.toThrow(
        "Unexpected system app location for " + app,
      );
      expect(JSON.stringify(calls)).not.toMatch(/install|instrument/);
      expect(events).toEqual([]);
    }
  }
});

test("reject missing or unexpected driver paths without reinstalling", async () => {
  for (const driver of [
    "",
    driverPath.replace("/data/", "/product/"),
    driverPath.replace("jellyselectiontests", "other"),
    driverPath.replace("base.apk", "split.apk"),
    driverPath + "\n" + driverPath,
    driverPath + " private",
  ]) {
    const { run, calls, events } = fixture(reopen, { driver });
    await expect(run("reopen")).rejects.toThrow(
      /^Unexpected Jelly selection driver location$/,
    );
    expect(calls).toHaveLength(3);
    expect(events).toEqual([]);
  }
});

test("omit raw install and command failures", async () => {
  const rejected = fixture(pass, { install: "Failure [private]" });
  await expect(rejected.run()).rejects.toThrow(
    /^Jelly selection installation failed$/,
  );
  expect(rejected.calls).toHaveLength(3);
  expect(rejected.events).toEqual([]);
  const aborted = fixture(Error("private"));
  await expect(aborted.run()).rejects.toThrow(
    /^Jelly selection command failed$/,
  );
  expect(aborted.events).toEqual([]);
});

test("report only the known failing stage and source line", async () => {
  for (const phase of ["select", "reopen"] as const) {
    const cases = phase === "select" ? steps : restored;
    for (const stage of ["setup", ...cases.split(",")]) {
      const { run, events } = fixture(fail.replace("first_menu", stage));
      await expect(run(phase)).rejects.toThrow(
        new RegExp(`^Jelly selection failed at ${stage} line 45$`),
      );
      expect(events).toEqual([]);
    }
  }
});

test("reject evidence from the wrong phase and incomplete reboot checks", async () => {
  for (const [phase, output] of [
    ["select", reopen],
    ["select", fail.replace("first_menu", "restored")],
    ["reopen", pass],
    ["reopen", fail],
    ["reopen", reopen.replace(",isolated", "")],
    ["reopen", reopen.replace(",simulated_link", "")],
    ["reopen", reopen.replace(restored, "isolated,restored,simulated_link")],
    ["reopen", "INSTRUMENTATION_RESULT: result=PASS\n" + reopen],
  ] as const) {
    const { run, events } = fixture(output);
    await expect(run(phase)).rejects.toThrow(
      /^Invalid Jelly selection result$/,
    );
    expect(events).toEqual([]);
  }
});

test("reject malformed or inconsistent evidence without printing fields", async () => {
  for (const output of [
    "",
    pass.replace(/,draft_menu.*/, ""),
    pass.replace("first_menu,", ""),
    pass.replace("second_preview", "first_preview"),
    pass.replace("PASS", "FAIL"),
    pass.replace("-1", "0"),
    pass + "\nprivate",
    "INSTRUMENTATION_CODE: 0\n" + pass,
    "INSTRUMENTATION_RESULT: result=PASS\n" + pass,
    "INSTRUMENTATION_RESULT: failed=setup\n" + pass,
    "INSTRUMENTATION_FAILED: private\n" + pass,
    fail.replace("0", "-1"),
    fail.replace("FAIL", "PASS"),
    fail.replace("first_menu", "first_select"),
    fail.replace("first_menu", "private"),
    fail.replace("45", "45 private"),
    fail.replace("45", ""),
    "INSTRUMENTATION_RESULT: line=12\n" + fail,
  ]) {
    const { run, events } = fixture(output);
    await expect(run()).rejects.toThrow(/^Invalid Jelly selection result$/);
    expect(events).toEqual([]);
  }
});
