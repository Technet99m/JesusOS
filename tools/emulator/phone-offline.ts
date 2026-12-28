import { setupPhoneGuest } from "./phone-guest";
import { withDebugSettings } from "./debug-settings";
import { randomInt, randomBytes } from "node:crypto";
import { isDeepStrictEqual } from "node:util";
import { AdbFailure } from "./host";
import { join } from "node:path";
import { checkLineageShell, sha256 } from "./identity";
import type { RecordStep } from "./live-t3";

type Command = (
  args: string[],
  ms?: number,
  input?: Uint8Array,
) => Promise<string>;

// Only invoked on a freshly wiped, authenticated, checksummed userdebug phone.
// The host stages binaries and reads the test verdict. All agent logic is in the guest.
async function testLocalAgent(
  dir: string,
  boot: string,
  command: Command,
  record: RecordStep,
  uid: string,
  mode: "practice" | "parcel" | "secure" | "dialog",
) {
  await checkLineageShell(command, boot);
  const shell = (line: string, ms = 15000) =>
    command(["shell", "-T", line], ms);
  const guest = "/data/local/tmp/jesus-" + crypto.randomUUID();
  const stage = async (line: string, ms = 15000) => {
    const output = await shell(
      "cd " + guest + " && ( " + line + " ) 2>&1; echo STAGE_RC=$?",
      ms,
    );
    if (!output.endsWith("STAGE_RC=0")) {
      const reason = output.match(
        /bootstrap:[a-z-]+ errno=\d+|[Pp]ermission denied|[Nn]o such file or directory|[Nn]o space left on device|[Oo]peration not permitted|[Bb]ad archive|[Rr]ead-only file system/,
      )?.[0];
      throw Error("Guest stage failed (" + (reason ?? "unknown") + ")");
    }
    return output.slice(0, -10).trim();
  };
  async function waitBridge(uid: 0 | 2000) {
    for (let n = 0; n < 30; n++) {
      await Bun.sleep(500);
      try {
        if ((await shell("id -u", 2000)) === String(uid))
          return await checkLineageShell(command, boot, uid);
      } catch (e) {
        if (!(e instanceof AdbFailure)) throw e;
      }
    }
    throw Error("Guest debug bridge unavailable");
  }
  const root = await command(["root"]);
  if (/disabled|cannot|denied|not allowed|refused/i.test(root))
    throw Error("Guest debug bridge is disabled");
  await waitBridge(0);
  try {
    const domain = await shell("id -Z");
    if (!/^u:r:[a-z0-9_]+:s0$/.test(domain))
      throw Error("Unknown staging domain");
    await shell("mkdir -m 700 " + guest);
    record("Guest staging", { domain, globalPolicy: "Enforcing" });
    const files = ["static-check", "phone-probe", "phone-mcp"];

    for (const name of files) {
      const path = join(dir, name);
      const hash = await sha256(path);
      await command(["push", "-Z", path, guest + "/" + name], 120000);
      if ((await stage("sha256sum " + name, 65000)).split(" ")[0] !== hash)
        throw Error("Guest staging hash mismatch");
      record("Staged", { name, sha256: hash });
    }
    await checkLineageShell(command, boot, 0);
    await stage(
      "mkdir -m 755 root && mkdir root/etc && mkdir -p root/usr/local/bin && echo " +
        uid +
        " >root/etc/jesusos-phone-uid && chmod 644 root/etc/jesusos-phone-uid",
      120000,
    );
    for (const name of files.slice(1))
      await stage(
        "cp " +
          name +
          " root/usr/local/bin/" +
          name +
          " && chmod 755 root/usr/local/bin/" +
          name,
      );
    await stage("chmod 700 static-check");
    record("Guest runtime extracted", {});
    const result = await shell(
      "cd " + guest + " && ./static-check " + mode + " 2>&1; echo EXIT=$?",
      60000,
    );
    for (const line of result.split(/\r?\n/)) {
      if (
        /^(identity uid=5901|stage=phone-[a-z_-]{1,30} (failed|queued|pass|image and nodes|rejected|observed|blocked)|EXIT=\d+)$/.test(
          line,
        )
      )
        record("Local agent", { line });
    }
    if (
      !result.endsWith("EXIT=0") ||
      (mode === "parcel" && !result.includes("stage=phone-track observed")) ||
      !result.includes("identity uid=5901")
    )
      throw Error("In-guest agent verification failed");
  } finally {
    await checkLineageShell(command, boot, 0);
    await command(["unroot"]);
    await waitBridge(2000);
    record("Guest shell restored", {});
  }
}

export type ParcelAttempt = {
  taskId: string;
  attemptId: string;
  buildId: "failing" | "fixed";
  apkSha256: string;
};
export type ParcelReport = ParcelAttempt & {
  packageName: "org.jesusos.testparcel";
  scenario: "track";
  result: "fail" | "pass";
  failureCode: "STATUS_MISMATCH" | null;
  evidenceDigests: string[];
};

function validate(attempt: ParcelAttempt) {
  if (
    ![attempt.taskId, attempt.attemptId].every(
      (id) => typeof id === "string" && /^[A-Za-z0-9_-]{1,64}$/.test(id),
    ) ||
    !["failing", "fixed"].includes(attempt.buildId) ||
    typeof attempt.apkSha256 !== "string" ||
    !/^[0-9a-f]{64}$/.test(attempt.apkSha256)
  )
    throw Error("Invalid Parcel attempt");
}
function instrumentation(output: string) {
  const lines = output.trim().split(/\r?\n/);
  const fields = new Map<string, string>();
  for (const line of lines.slice(0, -1)) {
    const m = line.match(/^INSTRUMENTATION_RESULT: (\w+)=(.*)$/);
    if (!m || fields.has(m[1])) throw Error("Malformed Android verdict");
    fields.set(m[1], m[2]);
  }
  const failed = fields.get("failed");
  if (lines.at(-1) !== "INSTRUMENTATION_CODE: -1" || failed !== undefined)
    throw Error(
      "Phone test failed at " +
        (failed && /^[a-z_]{1,32}$/.test(failed) ? failed : "unknown"),
    );
  return fields;
}
export function readParcel(
  output: string,
  attempt: ParcelAttempt,
): ParcelReport {
  validate(attempt);
  const fields = instrumentation(output);
  const observed = fields.get("observed");
  const pass = observed === "Delivered";
  if (
    fields.size !== 4 ||
    (!pass && observed !== "Pending") ||
    fields.get("expected") !== "Delivered" ||
    fields.get("failedStep") !== (pass ? "none" : "verify_status")
  )
    throw Error("Unrecognised Parcel result");
  const evidence = [
    "parcel-evidence-v1",
    "package=org.jesusos.testparcel",
    "buildId=" + attempt.buildId,
    "apkSha256=" + attempt.apkSha256,
    "scenario=track",
    "step=verify_status",
    "expected=Delivered",
    "observed=" + observed,
  ].join("\n");
  const report: ParcelReport = {
    taskId: attempt.taskId,
    attemptId: attempt.attemptId,
    buildId: attempt.buildId,
    apkSha256: attempt.apkSha256,
    packageName: "org.jesusos.testparcel",
    scenario: "track",
    result: pass ? "pass" : "fail",
    failureCode: pass ? null : "STATUS_MISMATCH",
    evidenceDigests: [
      new Bun.CryptoHasher("sha256").update(evidence).digest("hex"),
    ],
  };
  let wire;
  try {
    wire = JSON.parse(fields.get("report") ?? "");
  } catch {
    throw Error("Invalid Parcel report");
  }
  if (!isDeepStrictEqual(wire, report)) throw Error("Parcel evidence mismatch");
  return report;
}

export async function runPhoneTests(
  dir: string,
  boot: string,
  command: Command,
  record: RecordStep,
  tests: ParcelAttempt[] = [],
): Promise<ParcelReport[]> {
  const reports: ParcelReport[] = [];
  const seen = new Set<string>();
  for (const attempt of tests) {
    validate(attempt);
    if (seen.has(attempt.attemptId)) throw Error("Duplicate Parcel attempt");
    seen.add(attempt.attemptId);
  }
  async function install(name: string, hash?: string) {
    await checkLineageShell(command, boot);
    const path = join(dir, name + ".apk");
    if (hash && (await sha256(path)) !== hash)
      throw Error("Unexpected Parcel APK");
    if (
      !/^Success$/m.test(
        await command(["install", "-r", "-t", "--user", "0", path], 60000),
      )
    )
      throw Error(name + " install failed");
  }
  async function instrument(name: string, driver: string, args: string) {
    await checkLineageShell(command, boot);
    const output = await command(
      [
        "shell",
        "am instrument -w -r --user 0 -e phase " +
          name +
          " " +
          args +
          " org.jesusos.phoneagenttests/." +
          driver,
      ],
      40000,
    );
    return output;
  }
  async function phase(name: string, driver: string, args: string) {
    const fields = instrumentation(await instrument(name, driver, args));
    if (fields.get("passed") !== name || fields.get("result") !== "PASS")
      throw Error(name + " failed");
    record("Phone UI", { phase: name });
  }
  // The offline probe runs under the userdebug su domain. Updating a
  // preinstalled controller leaves its system-app identity intact, so it
  // would reject that peer. Check before installing or enabling debugging.
  await checkLineageShell(command, boot);
  const installed = await command([
    "shell",
    "pm list packages -s --user 0 org.jesusos.phoneagent",
  ]);
  if (installed.split(/\r?\n/).includes("package:org.jesusos.phoneagent"))
    throw Error(
      "Offline and Parcel checks need an image without preinstalled Phone Use",
    );
  if (!tests.length) await install("PhonePractice");
  await install("PhoneAgentTests");
  await withDebugSettings(dir, boot, command, record, async () => {
    const { uid, restore } = await setupPhoneGuest(dir, boot, command);
    try {
      if (!tests.length) {
        const target = String(randomInt(10000, 100000)),
          note = randomBytes(5).toString("hex");
        const args =
          "-e mode semantic -e target " +
          target +
          " -e note " +
          note +
          " -e timeout 5";
        for (const action of [
          "stop",
          "takeover",
          "rotation",
          "secure",
          "dialog",
        ] as const) {
          const guarded = action === "secure" || action === "dialog";
          await phase(
            "seed",
            "PracticeSetup",
            "-e mode " +
              (guarded ? action : "semantic") +
              " -e target " +
              target,
          );
          await phase("start", "PhoneAgentTests", args);
          await testLocalAgent(
            dir,
            boot,
            command,
            record,
            uid,
            guarded ? action : "practice",
          );
          await phase(action, "PhoneAgentTests", args);
        }
      }
      for (const attempt of tests) {
        await install(attempt.buildId, attempt.apkSha256);
        // Replacing a foreground package can restart its last activity. Start cold each time.
        await checkLineageShell(command, boot);
        await command([
          "shell",
          "am force-stop --user 0 org.jesusos.testparcel",
        ]);
        const args =
          "-e taskId " +
          attempt.taskId +
          " -e attemptId " +
          attempt.attemptId +
          " -e buildId " +
          attempt.buildId +
          " -e apkSha256 " +
          attempt.apkSha256;
        let report: ParcelReport;
        try {
          await phase("parcel_start", "ParcelTests", args);
          await testLocalAgent(dir, boot, command, record, uid, "parcel");
          report = readParcel(
            await instrument("parcel_verify", "ParcelTests", args),
            attempt,
          );
        } finally {
          await checkLineageShell(command, boot);
          const count = await command([
            "shell",
            "logcat -d -b crash -v raw | grep -c '^Process: org[.]jesusos[.]testparcel, PID:' || true",
          ]);
          if (!/^\d+$/.test(count))
            throw Error("Parcel crash check unavailable");
          record("Parcel diagnostics", {
            attemptId: attempt.attemptId,
            crashesSinceBoot: Number(count),
          });
          if (count !== "0") throw Error("Test Parcel crashed");
        }
        reports.push(report);
        record("Parcel report", {
          report,
          expected: "Delivered",
          observed: report.result === "pass" ? "Delivered" : "Pending",
          failedStep: report.result === "pass" ? null : "verify_status",
        });
      }
    } finally {
      await restore();
    }
  });
  return reports;
}
