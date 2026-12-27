import { join } from "node:path";
import { checkLineageShell } from "./identity";

type Command = (args: string[], ms?: number) => Promise<string>;
const pkg = "org.jesusos.profiletests";
const phases = [
  "owner_seed",
  "other_seed",
  "owner_check",
  "other_clear",
] as const;

function requireReport(output: string, phase: string, uid: number) {
  const lines = output.split(/\r?\n/);
  const fields = lines.filter((line) =>
    line.startsWith("INSTRUMENTATION_RESULT: "),
  );
  if (
    lines.at(-1) !== "INSTRUMENTATION_CODE: -1" ||
    lines
      .slice(0, -1)
      .some((line) => /^INSTRUMENTATION_(CODE|FAILED)/.test(line)) ||
    lines.length !== 4 ||
    fields.length !== 3 ||
    !["result=PASS", "phase=" + phase, "uid=" + uid].every((field) =>
      fields.includes("INSTRUMENTATION_RESULT: " + field),
    )
  )
    throw Error("Profile storage check failed during " + phase);
}

// UserInfo.FLAG_EPHEMERAL | FLAG_FULL | FLAG_FOR_TESTING in the API 37 image.
const requiredFlags = 0x0100 | 0x0400 | 0x8000;

export async function testProfileUsers(
  dir: string,
  boot: string,
  command: Command,
  record: (step: string, data: object) => void,
) {
  const shell = (cmd: string, ms = 10000) => command(["shell", cmd], ms);
  const name =
    "JesusTest" + crypto.randomUUID().replaceAll("-", "").slice(0, 16);
  async function checkGuest(id?: number) {
    await checkLineageShell(command, boot);
    const rows = (await shell("pm list users"))
      .split(/\r?\n/)
      .map((row) => row.trim());
    if (
      rows.length !== (id === undefined ? 2 : 3) ||
      rows[0] !== "Users:" ||
      !/^UserInfo\{0:[^:{}]*:[a-f0-9]+\} running$/.test(rows[1])
    )
      throw Error("Expected only the original owner and requested test users");
    if (id !== undefined) {
      const user =
        /^UserInfo\{([1-9]\d*):([A-Za-z0-9]+):([a-f0-9]{1,8})\}( running)?$/.exec(
          rows[2],
        );
      if (
        !user ||
        user[1] !== String(id) ||
        user[2] !== name ||
        (parseInt(user[3], 16) & requiredFlags) !== requiredFlags
      )
        throw Error("Temporary user identity mismatch");
    }
  }
  async function appUid(id: number) {
    const info = await shell("pm list packages -U --user " + id + " " + pkg);
    const uid = Number(info.split(" uid:")[1]);
    const appId = uid - id * 100000;
    if (
      !Number.isSafeInteger(uid) ||
      appId < 10000 ||
      appId > 19999 ||
      info !== "package:" + pkg + " uid:" + uid
    )
      throw Error("Unexpected profile test application UID");
    return uid;
  }
  async function runPhase(
    phase: (typeof phases)[number] | "owner_clear",
    user: number,
    uid: number,
  ) {
    const output = await shell(
      "am instrument --user " +
        user +
        " -w -r -e phase " +
        phase +
        " " +
        pkg +
        "/org.jesusos.wireguard.IsolationTests",
      60000,
    );
    requireReport(output, phase, uid);
    record("WireGuard profile storage", { phase, user, uid });
  }
  await checkGuest();
  const capacity = /^Maximum supported switchable users: (\d+)$/.exec(
    await shell("pm get-max-users"),
  );
  if (!capacity || Number(capacity[1]) < 2)
    throw Error("Secondary users unavailable");
  const installed = await command(
    ["install", "-t", "--user", "0", join(dir, "ProfileTests.apk")],
    60000,
  );
  if (!/^Success$/m.test(installed))
    throw Error("Profile test installation failed");
  const ownerUid = await appUid(0);
  await checkGuest();
  // Without both an acknowledged ID and a matching inventory, stop the
  // disposable emulator. Never infer an ID from the list or retry creation.
  const created = /^Success: created user id ([1-9]\d{1,4})$/.exec(
    await shell("pm create-user --ephemeral --for-testing " + name, 60000),
  );
  if (!created || Number(created[1]) > 21473)
    throw Error("Temporary user creation not confirmed");
  const id = Number(created[1]);
  let failure: unknown;
  try {
    await checkGuest(id);
    if (
      (await shell("am start-user -w " + id, 60000)) !==
        "Success: user started" ||
      (await shell("am get-started-user-state " + id)) !== "RUNNING_UNLOCKED"
    )
      throw Error("Background user did not unlock");
    await shell(
      "cmd package install-existing --user " + id + " --wait " + pkg,
      60000,
    );
    const otherUid = await appUid(id);
    if (otherUid !== id * 100000 + ownerUid)
      throw Error("Profile test app IDs differ");
    for (const phase of phases) {
      await checkGuest(id);
      const other = phase.startsWith("other_");
      await runPhase(phase, other ? id : 0, other ? otherUid : ownerUid);
    }
  } catch (error) {
    failure = error;
  }
  try {
    await checkGuest(id);
    if (
      (await shell("pm remove-user --wait " + id, 60000)) !==
      "Success: removed user"
    )
      throw Error("Temporary user removal not confirmed");
    await checkGuest();
    record("Temporary user removed", { user: id });
  } catch (error) {
    if (failure) throw Error(String(failure) + "; cleanup: " + String(error));
    throw error;
  }
  if (failure) throw failure;
  // Reopen the original after both the secondary profile and its Android user are gone.
  await runPhase("owner_clear", 0, ownerUid);
}
