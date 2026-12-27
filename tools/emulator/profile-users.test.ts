import { expect, test } from "bun:test";
import { GuestIdentityError } from "./identity";
import {
  type ProbeUsers,
  testProfileUsers,
  withProbeUsers,
} from "./profile-users";

const probePkg = "org.jesusos.wgprobe";
const boot = "e10607ea-ffa4-4216-84ac-3b07df6dbddd";
const create = "pm create-user --ephemeral --for-testing ";
const remove = "pm remove-user --wait 17";
const owner = "Users:\n\tUserInfo{0:Owner:c13} running";

function guest(fault = "", pkg = "org.jesusos.profiletests") {
  let name = "",
    started = false,
    removed = false,
    runs = 0;
  const calls: string[] = [];
  const evidence: unknown[] = [];
  async function command(args: string[]) {
    if (args[0] === "install") {
      expect(args).toEqual([
        "install",
        "-t",
        "--user",
        "0",
        pkg === probePkg ? "/suite/ProbeApp.apk" : "/suite/ProfileTests.apk",
      ]);
      if (fault === "install") return "Failure";
      return "Success";
    }
    const [type, cmd] = args;
    expect(type).toBe("shell");
    calls.push(cmd);
    if (cmd.startsWith("cat /proc/sys/kernel/random/boot_id")) {
      if (fault === "brief-reboot" && started) {
        fault = "";
        return "new 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1";
      }
      const id = fault === "reboot" && started ? "new" : boot;
      const uid = fault === "root" ? 0 : 2000;
      return (
        id +
        " " +
        uid +
        " 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1"
      );
    }
    if (cmd === "pm list users") {
      if (fault === "unexpected")
        return owner + "\n\tUserInfo{10:Existing:400}";
      if (!name || (removed && fault !== "remains")) return owner;
      const current = started && fault === "replaced" ? "Replacement" : name;
      const bits = fault === "permanent" ? "400" : "a500";
      const stopped = started && fault === "stopped";
      if (stopped) fault = "";
      return (
        owner +
        "\n\tUserInfo{17:" +
        current +
        ":" +
        bits +
        "}" +
        (started && !stopped ? " running" : "") +
        (fault === "extra" && started ? "\n\tUserInfo{20:Unexpected:400}" : "")
      );
    }
    if (cmd === "pm get-max-users")
      return (
        "Maximum supported switchable users: " + (fault === "single" ? 1 : 4)
      );
    if (cmd.startsWith(create)) {
      expect(name).toBe("");
      name = cmd.slice(create.length);
      expect(name).toMatch(/^JesusTest[a-f0-9]{16}$/);
      if (fault === "lost") throw Error("lost acknowledgement");
      if (fault === "too-large") return "Success: created user id 100";
      return "Success: created user id " + (fault === "bad-id" ? "0" : "17");
    }
    if (cmd === "am start-user -w 17") {
      if (fault === "start-timeout") throw Error("start timeout");
      started = true;
      return "Success: user started";
    }
    if (cmd === "am get-started-user-state 17")
      return fault === "locked" ? "RUNNING_LOCKED" : "RUNNING_UNLOCKED";
    if (cmd === "cmd package install-existing --user 17 --wait " + pkg)
      return "";
    if (cmd === "pm list packages -U --user 0 " + pkg)
      return (
        "package:" + pkg + " uid:" + (fault === "system" ? "1000" : "10193")
      );
    if (cmd === "pm list packages -U --user 17 " + pkg && fault === "ambiguous")
      return "package:" + pkg + " uid:1710193\npackage:other uid:1710194";
    if (cmd === "pm list packages -U --user 17 " + pkg)
      return (
        "package:" +
        pkg +
        " uid:" +
        (fault === "wrong-app" ? "1710194" : "1710193")
      );
    if (cmd.startsWith("am instrument")) {
      if (fault === "identity-error")
        throw new GuestIdentityError("Storage guest changed");
      const phase = [
        "owner_seed",
        "other_seed",
        "owner_check",
        "other_clear",
        "owner_clear",
      ][runs++];
      const user = phase.startsWith("other_") ? 17 : 0;
      expect(cmd).toBe(
        "am instrument --user " +
          user +
          " -w -r -e phase " +
          phase +
          " " +
          pkg +
          "/org.jesusos.wireguard.IsolationTests",
      );
      const pass = [
        "INSTRUMENTATION_RESULT: phase=" + phase,
        "INSTRUMENTATION_RESULT: uid=" + (user * 100000 + 10193),
        "INSTRUMENTATION_RESULT: result=PASS",
        "INSTRUMENTATION_CODE: -1",
      ].join("\n");
      expect(removed).toBe(phase === "owner_clear");
      if (phase === "owner_seed" && fault === "wrong-owner")
        return pass.replace("10193", "10194");
      if (phase === "other_seed") {
        if (fault === "abort")
          return "INSTRUMENTATION_ABORTED: private\n" + pass;
        if (fault === "dual") return "INSTRUMENTATION_CODE: -1\n" + pass;
        if (fault === "both") return pass.replace("PASS", "FAIL");
        if (fault === "same-user") return pass.replace("1710193", "10193");
        if (fault === "phase") return pass.replace(phase, "owner_seed");
        if (fault === "error") return pass.replace("PASS", "FAIL");
        if (fault === "code") return "INSTRUMENTATION_CODE: 0\n" + pass;
        if (fault === "duplicate")
          return "INSTRUMENTATION_RESULT: uid=1710193\n" + pass;
        if (fault === "incomplete") return pass.replace("-1", "0");
        if (fault === "failed")
          return "INSTRUMENTATION_FAILED: private\n" + pass;
      }
      return pass;
    }
    if (cmd === remove) {
      expect(removed).toBeFalse();
      removed = true;
      if (fault === "reply-lost" || fault === "both")
        throw Error("removal timeout");
      return "Success: removed user";
    }
    throw Error("Unexpected command");
  }
  return {
    setFault(value: string) {
      fault = value;
    },
    probe: (run: (users: ProbeUsers) => Promise<void>) =>
      withProbeUsers(
        "/suite",
        boot,
        command,
        (...event) => evidence.push(event),
        run,
      ),
    run: () =>
      testProfileUsers("/suite", boot, command, (...event) =>
        evidence.push(event),
      ),
    calls,
    evidence,
  };
}

test("same application ID under distinct Android users, with verified cleanup", async () => {
  const g = guest();
  await g.run();
  expect(g.evidence).toEqual([
    ...["owner_seed", "other_seed", "owner_check", "other_clear"].map(
      (phase) => {
        const user = phase.startsWith("other_") ? 17 : 0;
        return [
          "WireGuard profile storage",
          { phase, user, uid: user * 100000 + 10193 },
        ];
      },
    ),
    ["Temporary user removed", { user: 17 }],
    [
      "WireGuard profile storage",
      { phase: "owner_clear", user: 0, uid: 10193 },
    ],
  ]);
  expect(g.calls.filter((c) => c.startsWith("pm remove-user"))).toEqual([
    remove,
  ]);
  expect(g.calls.at(-2)).toBe("pm list users");
});
test("never create on an unsafe guest or remove an unconfirmed user", async () => {
  for (const [fault, message] of Object.entries({
    unexpected: "original owner",
    single: "unavailable",
    root: "Unexpected debug",
    permanent: "identity mismatch",
    "bad-id": "not confirmed",
    lost: "lost acknowledgement",
    reboot: "Unexpected debug",
    "brief-reboot": "Unexpected debug",
    stopped: "not running",
    replaced: "identity mismatch",
    extra: "original owner",
  })) {
    const g = guest(fault);
    await expect(g.run()).rejects.toThrow(message);
    expect(g.calls.some((c) => c.startsWith("am instrument"))).toBeFalse();
    expect(g.calls.some((c) => c.startsWith("pm remove-user"))).toBeFalse();
    expect(g.calls.filter((c) => c.startsWith(create))).toHaveLength(
      ["unexpected", "single", "root"].includes(fault) ? 0 : 1,
    );
  }
});
test("fail after cleaning up a verified user if any storage phase is invalid", async () => {
  for (const fault of [
    "locked",
    "wrong-app",
    "start-timeout",
    "wrong-owner",
    "dual",
    "abort",
    "phase",
    "same-user",
    "error",
    "code",
    "duplicate",
    "incomplete",
    "failed",
  ]) {
    const g = guest(fault);
    await expect(g.run()).rejects.toThrow(
      /did not unlock|app IDs differ|start timeout|storage check failed during (owner|other)_seed$/,
    );
    expect(g.calls.filter((c) => c.startsWith("pm remove-user"))).toEqual([
      remove,
    ]);
    expect(g.evidence.at(-1)).toEqual(["Temporary user removed", { user: 17 }]);
    expect(g.evidence.length).toBeLessThanOrEqual(2);
  }
});
test("do not accept a successful removal reply while the user remains", async () => {
  const g = guest("remains");
  await expect(g.run()).rejects.toThrow("original owner");
  expect(g.evidence).toHaveLength(4);
});

test("never repeat removal or suppress a failed phase on cleanup timeout", async () => {
  for (const fault of ["reply-lost", "both"]) {
    const g = guest(fault);
    await expect(g.run()).rejects.toThrow(
      fault === "both"
        ? /other_seed; cleanup: Error: removal timeout/
        : /^removal timeout$/,
    );
    expect(g.calls.filter((c) => c === remove)).toHaveLength(1);
    expect(g.calls.at(-1)).toBe(remove);
  }
});

test("run the probe with two verified UIDs and remove the temporary user afterwards", async () => {
  const g = guest("", probePkg);
  const runs: ProbeUsers[] = [];
  await g.probe(async (users) => {
    expect(g.calls).toContain(
      "cmd package install-existing --user 17 --wait " + probePkg,
    );
    expect(g.calls).not.toContain(remove);
    expect(g.calls.at(-1)).toBe("pm list users");
    runs.push(users);
  });
  expect(runs).toEqual([{ user: 17, ownerUid: 10193, otherUid: 1710193 }]);
  expect(g.calls.filter((c) => c.startsWith("pm remove-user"))).toEqual([
    remove,
  ]);
  expect(g.calls.at(-1)).toBe("pm list users");
  expect(g.evidence).toEqual([["Temporary user removed", { user: 17 }]]);
});

test("reject unsafe probe setup before running the callback", async () => {
  for (const [fault, message, cleanup] of [
    ["install", "installation failed", false],
    ["system", "application UID", false],
    ["bad-id", "not confirmed", false],
    ["too-large", "not confirmed", false],
    ["permanent", "identity mismatch", false],
    ["brief-reboot", "Unexpected debug", false],
    ["stopped", "not running", false],
    ["locked", "did not unlock", true],
    ["ambiguous", "application UID", true],
    ["wrong-app", "app IDs differ", true],
  ] as const) {
    const g = guest(fault, probePkg);
    let ran = false;
    await expect(
      g.probe(async () => {
        ran = true;
      }),
    ).rejects.toThrow(message);
    expect(ran).toBeFalse();
    expect(g.calls.filter((c) => c.startsWith("pm remove-user"))).toEqual(
      cleanup ? [remove] : [],
    );
  }
});

test("stop immediately when a storage or probe callback reports a guest identity failure", async () => {
  const storage = guest("identity-error");
  await expect(storage.run()).rejects.toThrow("Storage guest changed");
  expect(storage.calls.at(-1)).toMatch(/^am instrument/);
  expect(storage.calls).not.toContain(remove);

  const probe = guest("", probePkg);
  let callCount = 0;
  await expect(
    probe.probe(async () => {
      callCount = probe.calls.length;
      throw new GuestIdentityError("Probe guest changed");
    }),
  ).rejects.toThrow("Probe guest changed");
  expect(probe.calls).toHaveLength(callCount);
  expect(probe.calls).not.toContain(remove);
});

test("never remove after the probe leaves a rooted bridge or a changed guest", async () => {
  for (const [fault, message] of Object.entries({
    root: "Unexpected debug",
    reboot: "Unexpected debug",
    replaced: "identity mismatch",
    extra: "original owner",
  })) {
    const g = guest("", probePkg);
    await expect(
      g.probe(async () => {
        g.setFault(fault);
      }),
    ).rejects.toThrow(message);
    expect(g.calls.some((c) => c.startsWith("pm remove-user"))).toBeFalse();
    expect(g.evidence).toHaveLength(0);
  }
});

test("report probe failures even when verified removal also fails", async () => {
  for (const fault of ["", "reply-lost", "remains"]) {
    const g = guest(fault, probePkg);
    await expect(
      g.probe(async () => {
        throw Error("probe failed");
      }),
    ).rejects.toThrow(fault ? /probe failed; cleanup:/ : /^probe failed$/);
    expect(g.calls.filter((c) => c === remove)).toHaveLength(1);
    expect(g.evidence).toHaveLength(fault ? 0 : 1);
  }
});
