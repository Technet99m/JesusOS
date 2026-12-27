// Test requests and scoped reports between one pinned PC T3 thread and an
// isolated phone. Nothing here opens a transport. The caller moves the strings.
// Errors carry fixed codes only: a rejected message may hold private text.

import { Database } from "bun:sqlite";
import { closeSync, constants, openSync } from "node:fs";
import { isAbsolute } from "node:path";

// The app was tried and this build needs a fix.
export const appFailures = [
  "INSTALL_FAILED",
  "LAUNCH_FAILED",
  "CRASH",
  "TIMEOUT",
  "STATUS_MISMATCH",
  "ASSERTION_FAILED",
] as const;
// Also sent as "fail", but says nothing about the app. A new attempt may use
// the same build.
export const runnerFailures = [
  "ARTIFACT_MISMATCH",
  "UNSUPPORTED_SCENARIO",
  "INTERRUPTED",
  "RUNNER_ERROR",
] as const;

export type Result = "pass" | "fail";
type RunnerFailure = (typeof runnerFailures)[number];
export type FailureCode = (typeof appFailures)[number] | RunnerFailure;
export type TestRequest = {
  taskId: string;
  attemptId: string;
  buildId: string;
  apkSha256: string;
  packageName: string;
  scenario: string;
};
export type TestReport = TestRequest & {
  result: Result;
  failureCode: FailureCode | null;
  evidenceDigests: string[];
};
export type Origin = { environmentId: string; threadId: string };
export type Notice = { origin: Origin; report: TestReport };
export type ErrorCode =
  | "malformed"
  | "wrong_origin"
  | "wrong_task"
  | "wrong_artifact"
  | "unknown_attempt"
  | "conflict"
  | "attempt_open"
  | "task_closed"
  | "build_failed"
  | "too_many_attempts"
  | "busy"
  | "store_unavailable";

export class ContractError extends Error {
  constructor(readonly code: ErrorCode) {
    super("app test: " + code);
    this.name = "ContractError";
  }
}

function check(ok: unknown, code: ErrorCode): asserts ok {
  if (!ok) throw new ContractError(code);
}

export const maxAttempts = 10;
const maxMessage = 4096;
const maxDigests = 8;
const idPattern = /^[a-z0-9][a-z0-9-]{0,63}$/;
const uuidPattern = /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/;
const digestPattern = /^[0-9a-f]{64}$/;
const packagePattern = /^[a-zA-Z]\w*(?:\.[a-zA-Z]\w*)+$/;
const scenarioPattern = /^[a-z][a-z0-9_-]{0,63}$/;
const threadPattern = /^[A-Za-z0-9][A-Za-z0-9._:-]{0,199}$/;

const requestKeys = [
  "taskId",
  "attemptId",
  "buildId",
  "apkSha256",
  "packageName",
  "scenario",
] as const;
const reportKeys = [
  ...requestKeys,
  "result",
  "failureCode",
  "evidenceDigests",
] as const;

export function sha256(bytes: Uint8Array) {
  return new Bun.CryptoHasher("sha256").update(bytes).digest("hex");
}

function matches(value: unknown, pattern: RegExp, max = 200) {
  return (
    typeof value === "string" && value.length <= max && pattern.test(value)
  );
}

// Returns a copy with the fields in a fixed order, or refuses unknown ones.
function fields(value: unknown, keys: readonly string[]) {
  check(
    typeof value === "object" && value !== null && !Array.isArray(value),
    "malformed",
  );
  const input = value as Record<string, unknown>;
  check(
    Object.keys(input).sort().join() === [...keys].sort().join(),
    "malformed",
  );
  return Object.fromEntries(keys.map((key) => [key, input[key]]));
}

function checkRequest(value: Record<string, unknown>) {
  check(
    matches(value.taskId, idPattern) &&
      matches(value.attemptId, idPattern) &&
      matches(value.buildId, idPattern) &&
      matches(value.apkSha256, digestPattern) &&
      matches(value.packageName, packagePattern) &&
      matches(value.scenario, scenarioPattern),
    "malformed",
  );
}

export function parseRequest(value: unknown): TestRequest {
  const request = fields(value, requestKeys);
  checkRequest(request);
  return request as TestRequest;
}

export function parseReport(value: unknown): TestReport {
  const report = fields(value, reportKeys);
  checkRequest(report);
  const { result, failureCode, evidenceDigests: digests } = report;
  const codes: readonly unknown[] = [...appFailures, ...runnerFailures];
  check(
    (result === "pass" && failureCode === null) ||
      (result === "fail" && codes.includes(failureCode)),
    "malformed",
  );
  check(
    Array.isArray(digests) &&
      digests.length <= maxDigests &&
      digests.every((digest) => matches(digest, digestPattern)) &&
      new Set(digests).size === digests.length &&
      (result !== "pass" || digests.length > 0),
    "malformed",
  );
  return report as TestReport;
}

export const encodeRequest = (value: unknown) =>
  JSON.stringify(parseRequest(value));
export const encodeReport = (value: unknown) =>
  JSON.stringify(parseReport(value));

function decode<T>(text: string, parse: (value: unknown) => T): T {
  check(typeof text === "string" && text.length <= maxMessage, "malformed");
  let value;
  try {
    value = JSON.parse(text);
  } catch {
    throw new ContractError("malformed");
  }
  return parse(value);
}

// One process owns a store at a time. The kernel drops the lock if it dies.
function openStore(path: string, schema: string) {
  let db: Database | undefined;
  try {
    if (!isAbsolute(path)) throw Error();
    closeSync(
      openSync(
        path,
        constants.O_RDWR | constants.O_CREAT | constants.O_NOFOLLOW,
        0o600,
      ),
    );
    db = new Database(path, { strict: true });
    db.exec("PRAGMA locking_mode=EXCLUSIVE; PRAGMA synchronous=FULL");
    db.exec("BEGIN EXCLUSIVE; " + schema + "; COMMIT");
    return db;
  } catch {
    db?.close();
    throw new ContractError("store_unavailable");
  }
}

type AttemptRef = Pick<TestRequest, "taskId" | "attemptId">;
type HostRow = { request: string; report: string | null };

// The PC side. The pin comes from the host's own configuration and never
// appears in a message, so the phone cannot name or change the destination.
export class TestHost {
  private readonly db: Database;
  private readonly origin: Origin;

  constructor(path: string, origin: Origin) {
    check(
      matches(origin.environmentId, uuidPattern) &&
        matches(origin.threadId, threadPattern),
      "malformed",
    );
    this.origin = {
      environmentId: origin.environmentId,
      threadId: origin.threadId,
    };
    this.db = openStore(
      path,
      `CREATE TABLE IF NOT EXISTS pin (
         one INTEGER PRIMARY KEY CHECK (one = 1), origin TEXT NOT NULL);
       CREATE TABLE IF NOT EXISTS host_attempt (
         seq INTEGER PRIMARY KEY, task TEXT NOT NULL, id TEXT NOT NULL,
         request TEXT NOT NULL, report TEXT,
         claimed INTEGER NOT NULL DEFAULT 0, UNIQUE (task, id))`,
    );
    const pin = JSON.stringify(this.origin);
    this.db.query("INSERT OR IGNORE INTO pin VALUES (1, ?)").run(pin);
    const saved = this.db
      .query<{ origin: string }, []>("SELECT origin FROM pin")
      .get();
    if (saved?.origin !== pin) {
      this.close();
      throw new ContractError("wrong_origin");
    }
  }

  // `caller` must come from the authenticated T3 context, not from a message.
  request(caller: Origin, value: unknown): "created" | "duplicate" {
    check(
      caller.environmentId === this.origin.environmentId &&
        caller.threadId === this.origin.threadId,
      "wrong_origin",
    );
    const next = parseRequest(value);
    const text = JSON.stringify(next);
    return this.db.transaction(() => {
      const known = this.row(next);
      if (known) {
        check(known.request === text, "conflict");
        return "duplicate";
      }
      const task = this.db
        .query<HostRow, [string]>(
          "SELECT request, report FROM host_attempt WHERE task = ?",
        )
        .all(next.taskId)
        .map((row) => ({
          request: JSON.parse(row.request) as TestRequest,
          report: row.report ? (JSON.parse(row.report) as TestReport) : null,
        }));
      for (const { request, report } of task) {
        check(
          request.packageName === next.packageName &&
            request.scenario === next.scenario,
          "wrong_task",
        );
        check(report, "attempt_open");
        check(report.result !== "pass", "task_closed");
        const sameApk = request.apkSha256 === next.apkSha256;
        const sameBuild = request.buildId === next.buildId;
        const tested = !runnerFailures.some(
          (code) => code === report.failureCode,
        );
        check(!sameApk || !tested, "build_failed");
        // Within a task, a build ID and an artifact always go together.
        check(sameApk === sameBuild, "wrong_artifact");
      }
      check(task.length < maxAttempts, "too_many_attempts");
      this.db
        .query("INSERT INTO host_attempt (task, id, request) VALUES (?, ?, ?)")
        .run(next.taskId, next.attemptId, text);
      return "created";
    })();
  }

  // Requests without a report. Delivering one again is safe.
  pending(): string[] {
    return this.db
      .query<{ request: string }, []>(
        "SELECT request FROM host_attempt WHERE report IS NULL ORDER BY seq",
      )
      .all()
      .map((row) => row.request);
  }

  // A duplicate changes nothing and never causes another notice.
  accept(text: string): "accepted" | "duplicate" {
    const report = decode(text, parseReport);
    const saved = JSON.stringify(report);
    return this.db.transaction(() => {
      const row = this.row(report);
      check(row, "unknown_attempt");
      const request = JSON.parse(row.request) as TestRequest;
      check(
        report.packageName === request.packageName &&
          report.scenario === request.scenario,
        "wrong_task",
      );
      check(
        report.buildId === request.buildId &&
          report.apkSha256 === request.apkSha256,
        "wrong_artifact",
      );
      if (row.report) {
        check(row.report === saved, "conflict");
        return "duplicate";
      }
      this.db
        .query("UPDATE host_attempt SET report = ? WHERE task = ? AND id = ?")
        .run(saved, report.taskId, report.attemptId);
      return "accepted";
    })();
  }

  // Hands each report to the caller once, for the pinned thread only. The claim
  // is saved first: a lost send stays lost instead of being repeated. A claim
  // does not prove that anything reached T3.
  claimNotice(): Notice | null {
    const row = this.db
      .query<{ report: string }, []>(
        `UPDATE host_attempt SET claimed = 1 WHERE seq = (
           SELECT min(seq) FROM host_attempt
           WHERE report IS NOT NULL AND claimed = 0)
         RETURNING report`,
      )
      .get();
    return (
      row && { origin: { ...this.origin }, report: JSON.parse(row.report) }
    );
  }

  close() {
    this.db.close();
  }

  private row({ taskId, attemptId }: AttemptRef) {
    return this.db
      .query<
        HostRow,
        [string, string]
      >("SELECT request, report FROM host_attempt WHERE task = ? AND id = ?")
      .get(taskId, attemptId);
  }
}

// Evidence is hashed here and then dropped. Only digests are stored or sent.
export type Outcome = {
  result: Result;
  failureCode: FailureCode | null;
  evidence: Uint8Array[];
};
export type Scenario = (
  apk: Uint8Array,
  request: TestRequest,
) => Promise<Outcome>;

type RunnerRow = { request: string; started: number; report: string | null };

// The phone side of the fixture. The owner registers scenarios in code as
// "package/scenario". A message can only pick one of them.
export class TestRunner {
  private readonly db: Database;

  constructor(
    path: string,
    private readonly scenarios: ReadonlyMap<string, Scenario>,
  ) {
    this.db = openStore(
      path,
      `CREATE TABLE IF NOT EXISTS runner_attempt (
         task TEXT NOT NULL, id TEXT NOT NULL, request TEXT NOT NULL,
         started INTEGER NOT NULL DEFAULT 0, report TEXT,
         PRIMARY KEY (task, id))`,
    );
    // Started by a process that is gone. It may have acted, so never rerun it.
    for (const row of this.db
      .query<
        RunnerRow,
        []
      >("SELECT * FROM runner_attempt WHERE started = 1 AND report IS NULL")
      .all())
      this.finish(JSON.parse(row.request), untested("INTERRUPTED"));
  }

  // Saves a request without running it. Returns the saved report, if any. This
  // is the only way to fetch a report again, so the phone never starts traffic.
  receive(text: string): string | null {
    const request = decode(text, parseRequest);
    const saved = JSON.stringify(request);
    this.db
      .query(
        "INSERT OR IGNORE INTO runner_attempt (task, id, request) VALUES (?, ?, ?)",
      )
      .run(request.taskId, request.attemptId, saved);
    const row = this.row(request);
    check(row?.request === saved, "conflict");
    return row.report;
  }

  // Runs an attempt at most once, on the exact bytes that were hashed.
  async run(attempt: AttemptRef, apk: Uint8Array): Promise<string> {
    const row = this.row(attempt);
    check(row, "unknown_attempt");
    if (row.report) return row.report;
    const request = JSON.parse(row.request) as TestRequest;
    const bytes = apk.slice();
    const started = this.db
      .query(
        "UPDATE runner_attempt SET started = 1 WHERE task = ? AND id = ? AND started = 0",
      )
      .run(attempt.taskId, attempt.attemptId);
    check(started.changes === 1, "busy");
    if (sha256(bytes) !== request.apkSha256)
      return this.finish(request, untested("ARTIFACT_MISMATCH"));
    const scenario = this.scenarios.get(
      request.packageName + "/" + request.scenario,
    );
    if (!scenario)
      return this.finish(request, untested("UNSUPPORTED_SCENARIO"));
    let report;
    try {
      report = reportFor(request, await scenario(bytes, { ...request }));
    } catch {
      report = reportFor(request, untested("RUNNER_ERROR"));
    }
    return this.save(request, report);
  }

  close() {
    this.db.close();
  }

  private finish(request: TestRequest, outcome: Outcome) {
    return this.save(request, reportFor(request, outcome));
  }

  private save(request: TestRequest, report: string) {
    this.db
      .query("UPDATE runner_attempt SET report = ? WHERE task = ? AND id = ?")
      .run(report, request.taskId, request.attemptId);
    return report;
  }

  private row({ taskId, attemptId }: AttemptRef) {
    return this.db
      .query<
        RunnerRow,
        [string, string]
      >("SELECT * FROM runner_attempt WHERE task = ? AND id = ?")
      .get(taskId, attemptId);
  }
}

function untested(failureCode: RunnerFailure): Outcome {
  return { result: "fail", failureCode, evidence: [] };
}

function reportFor(request: TestRequest, outcome: Outcome) {
  return encodeReport({
    ...request,
    result: outcome.result,
    failureCode: outcome.failureCode,
    evidenceDigests: [...new Set(outcome.evidence.map(sha256))],
  });
}
