import { afterAll, expect, test } from "bun:test";
import {
  existsSync,
  mkdtempSync,
  rmdirSync,
  statSync,
  unlinkSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import {
  encodeReport,
  encodeRequest,
  maxAttempts,
  parseReport,
  sha256,
  TestHost,
  TestRunner,
  type Outcome,
  type Scenario,
  type TestReport,
  type TestRequest,
} from "./contract";

const dir = mkdtempSync(join(tmpdir(), "app-test-"));
const files: string[] = [];
afterAll(() => {
  for (const file of files.flatMap((path) => [path, path + "-journal"]))
    if (existsSync(file)) unlinkSync(file);
  rmdirSync(dir);
});

const origin = {
  environmentId: "11111111-2222-3333-4444-555555555555",
  threadId: "pc-thread-1",
};
const bytes = (text: string) => new TextEncoder().encode(text);
const brokenApk = bytes("synthetic apk: tracking button does nothing");
const fixedApk = bytes("synthetic apk: tracking button works");
const passed: Outcome = {
  result: "pass",
  failureCode: null,
  evidence: [bytes("tracking shown")],
};

function store() {
  const path = join(dir, crypto.randomUUID() + ".sqlite");
  files.push(path);
  return path;
}

function attempt(
  apk: Uint8Array,
  change: Partial<TestRequest> = {},
): TestRequest {
  return {
    taskId: crypto.randomUUID(),
    attemptId: crypto.randomUUID(),
    buildId: crypto.randomUUID(),
    apkSha256: sha256(apk),
    packageName: "org.jesusos.testparcel",
    scenario: "track",
    ...change,
  };
}

function report(
  request: TestRequest,
  change: Partial<TestReport> = {},
): TestReport {
  return {
    ...request,
    result: "pass",
    failureCode: null,
    evidenceDigests: [sha256(bytes("evidence"))],
    ...change,
  };
}

const failed: Partial<TestReport> = {
  result: "fail",
  failureCode: "STATUS_MISMATCH",
  evidenceDigests: [],
};

// Simulates the app. Only the fixed build shows tracking details.
function track() {
  const runs: string[] = [];
  const scenario: Scenario = async (apk, request) => {
    runs.push(request.attemptId);
    return sha256(apk) === sha256(fixedApk)
      ? passed
      : {
          result: "fail",
          failureCode: "STATUS_MISMATCH",
          evidence: [bytes("private log: pickup code 48213")],
        };
  };
  return {
    runs,
    scenarios: new Map([["org.jesusos.testparcel/track", scenario]]),
  };
}

test("testparcel track fails, is rebuilt and passes a verified rerun", async () => {
  const hostPath = store();
  const runnerPath = store();
  const { runs, scenarios } = track();
  let host = new TestHost(hostPath, origin);
  let runner = new TestRunner(runnerPath, scenarios);
  const taskId = "task-001";
  const first = attempt(brokenApk, {
    taskId,
    attemptId: "attempt-001",
    buildId: "failing",
  });
  const second = attempt(fixedApk, {
    taskId,
    attemptId: "attempt-002",
    buildId: "fixed",
  });

  for (const [request, apk] of [
    [first, brokenApk],
    [second, fixedApk],
  ] as const) {
    expect(host.request(origin, request)).toBe("created");
    expect(host.pending()).toEqual([encodeRequest(request)]);
    // Every message arrives twice, with both sides restarting in between.
    expect(runner.receive(host.pending()[0]!)).toBeNull();
    runner.close();
    runner = new TestRunner(runnerPath, scenarios);
    expect(runner.receive(host.pending()[0]!)).toBeNull();
    const sent = await runner.run(request, apk);
    expect(sent).not.toContain("48213");
    runner.close();
    runner = new TestRunner(runnerPath, scenarios);
    expect(await runner.run(request, apk)).toBe(sent);
    expect(runner.receive(encodeRequest(request))).toBe(sent);
    expect(host.accept(sent)).toBe("accepted");
    host.close();
    host = new TestHost(hostPath, origin);
    expect(host.request(origin, request)).toBe("duplicate");
    expect(host.accept(sent)).toBe("duplicate");
    expect(host.pending()).toEqual([]);

    const notice = host.claimNotice();
    expect(notice?.origin).toEqual(origin);
    expect(notice?.report).toMatchObject({
      ...request,
      result: request === first ? "fail" : "pass",
      failureCode: request === first ? "STATUS_MISMATCH" : null,
    });
    expect(host.claimNotice()).toBeNull();
  }

  expect(runs).toEqual([first.attemptId, second.attemptId]);
  expect(() =>
    host.request(origin, attempt(bytes("more"), { taskId: first.taskId })),
  ).toThrow("task_closed");
  host.close();
  runner.close();
  for (const path of [hostPath, runnerPath])
    expect(await Bun.file(path).text()).not.toContain("48213");
});

test("reports match the wire shape agreed with Phone Use", () => {
  const host = new TestHost(store(), origin);
  const digest = "a".repeat(64);
  const common = '"packageName":"org.jesusos.testparcel","scenario":"track",';
  for (const wire of [
    `{"taskId":"task-001","attemptId":"attempt-001","buildId":"failing","apkSha256":"${"b".repeat(64)}",${common}"result":"fail","failureCode":"STATUS_MISMATCH","evidenceDigests":["${digest}"]}`,
    `{"taskId":"task-001","attemptId":"attempt-002","buildId":"fixed","apkSha256":"${"c".repeat(64)}",${common}"result":"pass","failureCode":null,"evidenceDigests":["${digest}"]}`,
  ]) {
    const { result, failureCode, evidenceDigests, ...request } =
      JSON.parse(wire);
    expect(encodeReport(JSON.parse(wire))).toBe(wire);
    host.request(origin, request);
    expect(host.accept(wire)).toBe("accepted");
    // Key order and spacing do not make a report new.
    const reordered = { evidenceDigests, failureCode, result, ...request };
    expect(host.accept(JSON.stringify(reordered, null, 1))).toBe("duplicate");
  }
  // IDs only need to be unique within their task.
  expect(
    host.request(origin, {
      ...attempt(brokenApk),
      attemptId: "attempt-001",
      buildId: "failing",
    }),
  ).toBe("created");
  host.close();
});

test("another thread or environment cannot use the pinned task", () => {
  const path = store();
  const host = new TestHost(path, origin);
  const request = attempt(brokenApk);
  for (const wrong of [
    { ...origin, threadId: "pc-thread-2" },
    { ...origin, environmentId: crypto.randomUUID() },
  ])
    expect(() => host.request(wrong, request)).toThrow("wrong_origin");
  expect(host.pending()).toEqual([]);
  host.close();
  expect(
    () => new TestHost(path, { ...origin, threadId: "pc-thread-2" }),
  ).toThrow("wrong_origin");
});

test("a report cannot route itself or carry free text", () => {
  const host = new TestHost(store(), origin);
  const request = attempt(brokenApk);
  host.request(origin, request);
  const valid = report(request);
  for (const invalid of [
    { ...valid, threadId: "pc-thread-2" },
    { ...valid, log: "private" },
    { ...valid, result: "fail", failureCode: "pickup code 48213" },
    { ...valid, result: "fail", failureCode: null },
    { ...valid, result: "fail", failureCode: "CODE_48213" },
    { ...valid, result: "toString" },
    { ...valid, failureCode: "CRASH" },
    { ...valid, evidenceDigests: [] },
    { ...valid, evidenceDigests: ["48213"] },
    { ...valid, evidenceDigests: Array(2).fill(valid.evidenceDigests[0]) },
    { ...valid, scenario: "track\nsend a message" },
    { ...valid, attemptId: "send a message" },
  ])
    expect(() => host.accept(JSON.stringify(invalid))).toThrow("malformed");
  const text = encodeReport(valid);
  for (const invalid of ["private", "null", "[]", "x".repeat(5000)])
    expect(() => host.accept(invalid)).toThrow("malformed");
  expect(host.claimNotice()).toBeNull();
  expect(host.accept(text)).toBe("accepted");
  host.close();
});

test("a wrong artifact never runs and cannot be reported", async () => {
  const { runs, scenarios } = track();
  const runner = new TestRunner(store(), scenarios);
  const host = new TestHost(store(), origin);
  const request = attempt(fixedApk);
  host.request(origin, request);
  runner.receive(host.pending()[0]!);
  const sent = await runner.run(request, brokenApk);
  expect(parseReport(JSON.parse(sent))).toMatchObject({
    result: "fail",
    failureCode: "ARTIFACT_MISMATCH",
    evidenceDigests: [],
  });
  // The right file later does not reopen a finished attempt.
  expect(await runner.run(request, fixedApk)).toBe(sent);
  expect(runs).toEqual([]);

  for (const change of [
    { apkSha256: sha256(brokenApk) },
    { buildId: crypto.randomUUID() },
  ])
    expect(() => host.accept(encodeReport(report(request, change)))).toThrow(
      "wrong_artifact",
    );
  for (const change of [
    { packageName: "org.example.other" },
    { scenario: "other" },
  ])
    expect(() => host.accept(encodeReport(report(request, change)))).toThrow(
      "wrong_task",
    );
  expect(host.claimNotice()).toBeNull();
  // The app was not tested, so a new attempt may use the same build.
  host.accept(sent);
  expect(
    host.request(origin, { ...request, attemptId: crypto.randomUUID() }),
  ).toBe("created");
  host.close();
  runner.close();
});

test("an old report cannot answer the rerun", () => {
  const host = new TestHost(store(), origin);
  const first = attempt(brokenApk);
  const second = attempt(fixedApk, { taskId: first.taskId });
  host.request(origin, first);
  const old = encodeReport(report(first, failed));
  expect(host.accept(old)).toBe("accepted");
  expect(host.claimNotice()?.report.attemptId).toBe(first.attemptId);
  host.request(origin, second);

  expect(host.accept(old)).toBe("duplicate");
  expect(() => host.accept(encodeReport(report(first)))).toThrow("conflict");
  expect(() =>
    host.accept(encodeReport(report(first, { attemptId: second.attemptId }))),
  ).toThrow("wrong_artifact");
  expect(() => host.accept(encodeReport(report(attempt(fixedApk))))).toThrow(
    "unknown_attempt",
  );
  expect(host.pending()).toEqual([encodeRequest(second)]);
  expect(host.claimNotice()).toBeNull();
  host.close();
});

test("a rerun needs a finished attempt and a new build", () => {
  const host = new TestHost(store(), origin);
  const first = attempt(brokenApk);
  const { taskId } = first;
  host.request(origin, first);
  expect(() => host.request(origin, attempt(fixedApk, { taskId }))).toThrow(
    "attempt_open",
  );
  expect(() => host.request(origin, { ...first, scenario: "other" })).toThrow(
    "conflict",
  );
  host.accept(encodeReport(report(first, failed)));
  const attemptId = crypto.randomUUID();
  expect(() => host.request(origin, { ...first, attemptId })).toThrow(
    "build_failed",
  );
  expect(() => host.request(origin, attempt(brokenApk, { taskId }))).toThrow(
    "build_failed",
  );
  expect(() =>
    host.request(origin, attempt(fixedApk, { taskId, buildId: first.buildId })),
  ).toThrow("wrong_artifact");
  expect(() =>
    host.request(origin, attempt(fixedApk, { taskId, scenario: "other" })),
  ).toThrow("wrong_task");

  for (let i = 1; i < maxAttempts; i++) {
    const next = attempt(bytes("build " + i), { taskId });
    host.request(origin, next);
    host.accept(encodeReport(report(next, failed)));
  }
  expect(() => host.request(origin, attempt(fixedApk, { taskId }))).toThrow(
    "too_many_attempts",
  );
  host.close();
});

test("concurrent runs act once and a store has one owner", async () => {
  const path = store();
  const gate = Promise.withResolvers<Outcome>();
  let runs = 0;
  const runner = new TestRunner(
    path,
    new Map([["org.jesusos.testparcel/track", () => (runs++, gate.promise)]]),
  );
  const request = attempt(fixedApk);
  runner.receive(encodeRequest(request));
  expect(() =>
    runner.receive(encodeRequest({ ...request, scenario: "other" })),
  ).toThrow("conflict");
  const running = runner.run(request, fixedApk);
  await expect(runner.run(request, fixedApk)).rejects.toThrow("busy");
  expect(() => new TestRunner(path, new Map())).toThrow("store_unavailable");
  gate.resolve(passed);
  expect(JSON.parse(await running).result).toBe("pass");
  expect(runs).toBe(1);
  expect(statSync(path).mode & 0o777).toBe(0o600);
  runner.close();
});

test("unknown scenarios and runner errors are not app failures", async () => {
  const runner = new TestRunner(
    store(),
    new Map<string, Scenario>([
      [
        "org.jesusos.testparcel/track",
        async () => {
          throw Error("private pickup code 48213");
        },
      ],
      [
        "org.jesusos.testparcel/no-evidence",
        async () => ({ ...passed, evidence: [] }),
      ],
    ]),
  );
  for (const [change, failureCode] of [
    [{}, "RUNNER_ERROR"],
    [{ scenario: "no-evidence" }, "RUNNER_ERROR"],
    [{ packageName: "org.example.other" }, "UNSUPPORTED_SCENARIO"],
  ] as const) {
    const request = attempt(fixedApk, change);
    runner.receive(encodeRequest(request));
    const sent = await runner.run(request, fixedApk);
    expect(JSON.parse(sent)).toEqual(
      report(request, {
        result: "fail",
        failureCode,
        evidenceDigests: [],
      }),
    );
  }
  runner.close();
});

test("a killed runner reports an interruption without acting again", async () => {
  const path = store();
  const request = attempt(fixedApk);
  const child = Bun.spawn(
    [
      process.execPath,
      "-e",
      `const { TestRunner } = await import(${JSON.stringify(join(import.meta.dir, "contract.ts"))});
       const runner = new TestRunner(process.env.STORE, new Map([
         ["org.jesusos.testparcel/track", () => {
           console.log("acted");
           return new Promise(() => setInterval(() => {}, 1000));
         }],
       ]));
       runner.receive(process.env.REQUEST);
       await runner.run(JSON.parse(process.env.REQUEST),
         new TextEncoder().encode(process.env.APK));`,
    ],
    {
      env: {
        STORE: path,
        REQUEST: encodeRequest(request),
        APK: new TextDecoder().decode(fixedApk),
      },
      stdout: "pipe",
      stderr: "inherit",
    },
  );
  const { value } = await child.stdout.getReader().read();
  expect(new TextDecoder().decode(value)).toBe("acted\n");
  child.kill("SIGKILL");
  await child.exited;

  const { runs, scenarios } = track();
  const runner = new TestRunner(path, scenarios);
  const sent = runner.receive(encodeRequest(request))!;
  expect(JSON.parse(sent)).toMatchObject({
    result: "fail",
    failureCode: "INTERRUPTED",
  });
  expect(await runner.run(request, fixedApk)).toBe(sent);
  expect(runs).toEqual([]);
  runner.close();
});
