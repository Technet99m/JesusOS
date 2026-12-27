// Offline acceptance against the controller's real two-build report array.
// Run with a private empty db path. Never sends a message or replays UI actions.
import { existsSync, readFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { deepStrictEqual, equal } from "node:assert/strict";
import { TestHost, encodeReport, sha256 } from "./contract";

const [dir, input, store] = Bun.argv.slice(2);
if (!dir || !input || !store || existsSync(store))
  throw Error(
    "Supply APK directory, report array and a fresh private ledger path",
  );
const reports = JSON.parse(readFileSync(input, "utf8"));
if (!Array.isArray(reports) || reports.length !== 2)
  throw Error("Expected a fail and a rerun");
const origin = {
  environmentId: "11111111-2222-3333-4444-555555555555",
  threadId: "parcel-test",
};
const db = resolve(store);
process.umask(0o077);
let host = new TestHost(db, origin);
try {
  for (const [index, buildId] of ["failing", "fixed"].entries()) {
    const request = {
      taskId: "task-001",
      attemptId: index ? "attempt-002" : "attempt-001",
      buildId,
      packageName: "org.jesusos.testparcel",
      scenario: "track",
      apkSha256: sha256(readFileSync(join(dir, buildId + ".apk"))),
    };
    equal(host.request(origin, request), "created");
    const wire = encodeReport(reports[index]);
    equal(host.accept(wire), "accepted");
    host.close();
    host = new TestHost(db, origin);
    equal(host.accept(wire), "duplicate");
    const notice = host.claimNotice();
    deepStrictEqual(notice?.origin, origin);
    equal(notice?.report.result, index ? "pass" : "fail");
    equal(notice?.report.failureCode, index ? null : "STATUS_MISMATCH");
    equal(host.claimNotice(), null);
    console.log(
      request.attemptId,
      notice?.report.result,
      "one local notice, no send",
    );
  }
} finally {
  host.close();
}
