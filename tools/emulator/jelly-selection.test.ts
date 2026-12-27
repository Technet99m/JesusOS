import { expect, test } from "bun:test";
import { jellyPage, testJellySelection } from "./jelly-selection";

const marker = "ThreadCheck01ab2345cdef";
const steps =
  "page,first_menu,first_preview,first_discard,second_menu,second_preview,second_discard,returned";
const pass = [
  "INSTRUMENTATION_RESULT: passed=" + steps,
  "INSTRUMENTATION_RESULT: result=PASS",
  "INSTRUMENTATION_CODE: -1",
].join("\n");
const fail = [
  "INSTRUMENTATION_RESULT: result=FAIL",
  "INSTRUMENTATION_RESULT: line=45",
  "INSTRUMENTATION_RESULT: failed=first_select",
  "INSTRUMENTATION_CODE: 0",
].join("\n");

function fixture(output: string | Error, install = "Success", replaced = "") {
  const calls: unknown[] = [];
  const events: unknown[] = [];
  const run = (value = marker) =>
    testJellySelection(
      "/suite",
      value,
      async (args, ms) => {
        calls.push([args, ms]);
        if (args[1].startsWith("pm path ")) {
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
    await expect(run(value)).rejects.toThrow(
      /^Invalid Jelly selection marker$/,
    );
  }
  expect(calls).toEqual([]);
  expect(events).toEqual([]);
});

test("bound installation and instrumentation to the user 0 test APK", async () => {
  const { run, calls, events } = fixture(
    pass.replaceAll("\n", "\r\n"),
    "Performing Streamed Install\nSuccess",
  );
  await run();
  expect(calls).toEqual([
    [["shell", "pm path --user 0 org.lineageos.jelly"], 5000],
    [["shell", "pm path --user 0 org.jesusos.assistant"], 5000],
    [["install", "-t", "--user", "0", "/suite/JellySelectionTests.apk"], 60000],
    [
      [
        "shell",
        `am instrument -w -r --user 0 -e marker ${marker} org.jesusos.jellyselectiontests/.JellySelectionTests`,
      ],
      120000,
    ],
  ]);
  expect(events).toEqual([["Jelly selection", { passed: steps.split(",") }]]);
});

test("reject replaced system apps before installing the driver", async () => {
  for (const app of ["JesusAssistant", "Jelly"]) {
    const { run, calls, events } = fixture(pass, "Success", app);
    await expect(run()).rejects.toThrow(
      "Unexpected system app location for " + app,
    );
    expect(JSON.stringify(calls)).not.toContain("install");
    expect(events).toEqual([]);
  }
});

test("omit raw install and command failures", async () => {
  const rejected = fixture(pass, "Failure [private]");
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
  for (const stage of [
    "setup",
    "first_select",
    "second_select",
    ...steps.split(","),
  ]) {
    const { run, events } = fixture(fail.replace("first_select", stage));
    await expect(run()).rejects.toThrow(
      new RegExp(`^Jelly selection failed at ${stage} line 45$`),
    );
    expect(events).toEqual([]);
  }
});

test("reject malformed or inconsistent evidence without printing fields", async () => {
  for (const output of [
    "",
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
    fail.replace("first_select", "private"),
    fail.replace("45", "45 private"),
    fail.replace("45", ""),
    "INSTRUMENTATION_RESULT: line=12\n" + fail,
  ]) {
    const { run, events } = fixture(output);
    await expect(run()).rejects.toThrow(/^Invalid Jelly selection result$/);
    expect(events).toEqual([]);
  }
});
