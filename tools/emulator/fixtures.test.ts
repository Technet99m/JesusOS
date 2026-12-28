import { expect, test } from "bun:test";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { testFixtures } from "./fixtures";

test("requires complete fixture results and omits private output on failure", async () => {
  const root = mkdtempSync(join(tmpdir(), "fixture-test-"));
  const commands: string[][] = [];
  const events: string[] = [];
  let result = "INSTRUMENTATION_RESULT: result=PASS\nINSTRUMENTATION_CODE: -1";
  const invoke = () =>
    testFixtures(
      root,
      async (args) => {
        commands.push(args);
        return args[0] === "install" ? "Success" : result;
      },
      (step) => events.push(step),
    );
  try {
    await expect(invoke()).rejects.toThrow("Incomplete fixture");
    expect(commands).toHaveLength(0);
    for (const name of ["Assistant", "TestTarget", "FixtureTests"]) {
      await Bun.write(join(root, name + ".apk"), "fixture");
    }
    await expect(invoke()).rejects.toThrow("unknown stage");
    result =
      "secret\nINSTRUMENTATION_RESULT: failed=approval\nINSTRUMENTATION_CODE: 0";
    await expect(invoke()).rejects.toThrow(
      /^Fixture instrumentation failed at approval$/,
    );
    result = [
      "INSTRUMENTATION_RESULT: failed=shade",
      "INSTRUMENTATION_RESULT: runner_line=178",
      "INSTRUMENTATION_RESULT: message=secret",
      "INSTRUMENTATION_CODE: 0",
    ].join("\n");
    await expect(invoke()).rejects.toThrow(
      /^Fixture instrumentation failed at shade \(driver 178\)$/,
    );
    result = result.replace("178", "178-secret");
    await expect(invoke()).rejects.toThrow(
      /^Fixture instrumentation failed at shade$/,
    );
    expect(events).toHaveLength(0);
    result = [
      "INSTRUMENTATION_RESULT: result=PASS",
      "INSTRUMENTATION_RESULT: passed=form,preview,shade,cancel,approval,retry,assistant",
      "INSTRUMENTATION_CODE: -1",
    ].join("\n");
    const pass = result;
    for (const malformed of [
      pass.replace(",shade", ""),
      "INSTRUMENTATION_RESULT: result=PASS\n" + pass,
      "INSTRUMENTATION_RESULT: failed=private\n" + pass,
      "INSTRUMENTATION_CODE: 0\n" + pass,
      "INSTRUMENTATION_ABORTED: private\n" + pass,
    ]) {
      result = malformed;
      await expect(invoke()).rejects.toThrow(
        /^Fixture instrumentation failed at unknown stage$/,
      );
    }
    result = pass;
    await invoke();
    expect(events).toEqual(["fixture tests"]);
    expect(
      commands.slice(-4, -1).map((args) => args[2].split("/").at(-1)),
    ).toEqual(["Assistant.apk", "TestTarget.apk", "FixtureTests.apk"]);
  } finally {
    rmSync(root, { recursive: true });
  }
});
