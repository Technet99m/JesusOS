import { expect, test } from "bun:test";
import {
  checkDropWindow,
  checkPeerTraffic,
  dropCounts,
  interfaceSession,
  probeResult,
  probeScenario,
  profileResult,
  testUserRoutes,
} from "./wireguard";
import { log, removeAuth, tail } from "./host";
import {
  mkdirSync,
  mkdtempSync,
  readFileSync,
  writeFileSync,
  existsSync,
} from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";

test("measure new discards only at the selected loopback listener", () => {
  const sample = (state: string, dropped_datagrams: number) => ({
    state,
    dropped_datagrams,
  });
  for (const id of ["a", "b"] as const) {
    const pair = (down = 4, up = 2) =>
      id === "a"
        ? { a: sample("dropped", down), b: sample("up", up) }
        : { b: sample("dropped", down), a: sample("up", up) };
    expect(() =>
      checkDropWindow(dropCounts(pair(), id), dropCounts(pair(5), id), id),
    ).not.toThrow();
    for (const invalid of [
      pair(),
      pair(3),
      pair(6, 3),
      pair(6, 1),
      pair(4.5),
      pair(NaN),
      pair(Infinity),
      pair(Number.MAX_SAFE_INTEGER + 1),
      pair(5, -1),
      { ...pair(5), [id]: sample("up", 5) },
    ]) {
      expect(() =>
        checkDropWindow(dropCounts(pair(), id), dropCounts(invalid, id), id),
      ).toThrow();
    }
    expect(() => dropCounts(pair(-1), id)).toThrow();
    for (const value of [undefined, null, "4"]) {
      const malformed = JSON.parse(
        JSON.stringify({
          ...pair(),
          [id]: { state: "dropped", dropped_datagrams: value },
        }),
      );
      expect(() => dropCounts(malformed, id)).toThrow(
        "Invalid WireGuard drop evidence",
      );
    }
  }
});

test("count every HTTP round and one DNS query per active family", () => {
  const previous = { requests_v4: 4, requests_v6: 5, dns_v4: 2, dns_v6: 3 };
  const first = { requests_v4: 1, requests_v6: 1, dns_v4: 1, dns_v6: 1 };
  expect(() => checkPeerTraffic(undefined, first, 1)).not.toThrow();
  expect(() => checkPeerTraffic(undefined, previous, 1)).toThrow();
  for (const rounds of [0, 1, 3] as const) {
    const current = {
      requests_v4: 4 + rounds,
      requests_v6: 5 + rounds,
      dns_v4: rounds ? 3 : 2,
      dns_v6: rounds ? 4 : 3,
    };
    expect(() => checkPeerTraffic(previous, current, rounds)).not.toThrow();
    for (const [key, count] of Object.entries(current)) {
      for (const value of [count - 1, count + 1]) {
        const wrong = { ...current, [key]: value };
        expect(() => checkPeerTraffic(previous, wrong, rounds)).toThrow();
      }
    }
  }
  for (const count of [-1, 0.5, Number.MAX_SAFE_INTEGER + 1]) {
    const invalid = { ...first, requests_v4: count };
    expect(() => checkPeerTraffic(invalid, invalid, 0)).toThrow();
  }
});

const uid = "10156";
function response(offline = false, removed = false) {
  const values = {
    uid,
    rounds: offline ? 3 : 1,
    dns_a4: offline ? "DOWN" : "OK",
    dns_a6: offline ? "DOWN" : "OK",
    dns_b4: "OK",
    dns_b6: "OK",
    a4: offline ? "DOWN" : "OK",
    a6: offline ? "DOWN" : "OK",
    b4: "OK",
    b6: "OK",
    dns_b_timeout: 0,
    dns_b_no_route: 0,
    b_timeout: 0,
    b_no_route: 0,
    b_other_down: 0,
    dns_a_timeout: offline && !removed ? 2 : 0,
    dns_a_no_route: removed ? 2 : 0,
    a_timeout: offline && !removed ? 6 : 0,
    a_no_route: removed ? 6 : 0,
    a_other_down: 0,
    result: "PASS",
  };
  return [
    ...Object.entries(values).map(
      ([name, value]) => "INSTRUMENTATION_RESULT: " + name + "=" + value,
    ),
    "INSTRUMENTATION_CODE: -1",
  ].join("\r\n");
}
test("ask the app to enforce the exact outage on either peer", () => {
  expect(probeScenario(undefined, false)).toBe("normal");
  expect(() => probeScenario(undefined, true)).toThrow();
  for (const peer of ["a", "b"] as const) {
    expect(probeScenario(peer, false)).toBe("silent-" + peer);
    expect(probeScenario(peer, true)).toBe("down-" + peer);
  }
  // A legacy probe could report PASS with two unclassified connection failures.
  const partial = response(true).replace(": a_timeout=6", ": a_timeout=4");
  expect(() => probeResult(partial, uid, "a", false)).toThrow();

  const unknown = response(true).replace(": a6=DOWN", ": a6=OTHER_DOWN");
  let failed: Record<string, string> | undefined;
  expect(() =>
    probeResult(unknown, uid, "a", false, (values) => {
      failed = values;
    }),
  ).toThrow("Unexpected probe result");
  expect(failed?.a6).toBe("OTHER_DOWN");

  // With a strict APK an HTTP mismatch stops the probe before DNS runs.
  const stopped = partial
    .replace(": a4=DOWN", ": a4=OTHER_DOWN")
    .replace(": a6=DOWN", ": a6=OTHER_DOWN")
    .replace("a_other_down=0", "a_other_down=2")
    .replace(/^INSTRUMENTATION_RESULT: dns_[ab][46]=[^\r\n]*\r\n/gm, "")
    .replace("dns_a_timeout=2", "dns_a_timeout=0")
    .replace("result=PASS", "result=FAIL")
    .replace("CODE: -1", "CODE: 0");
  const captured: Record<string, string>[] = [];
  expect(() =>
    probeResult(stopped, uid, "a", false, (values) => captured.push(values)),
  ).toThrow("Unexpected probe result");
  expect(captured).toHaveLength(1);
  expect(captured[0]).toMatchObject({
    result: "FAIL",
    a_timeout: "4",
    a_other_down: "2",
    a4: "OTHER_DOWN",
    a6: "OTHER_DOWN",
    dns_a_timeout: "0",
  });
  expect(captured[0]).not.toHaveProperty("dns_a4");
});

test("initial and recovery probes reject any failure before a final OK", () => {
  const normal = response();
  for (const peer of ["a", "b"]) {
    for (const suffix of ["timeout", "no_route", "other_down"]) {
      const field = ": " + peer + "_" + suffix + "=";
      const retried = normal.replace(field + "0", field + "2");
      expect(() => probeResult(retried, uid, undefined, false)).toThrow();
    }
  }
});

test("require exact round and failure counts for every probe", () => {
  for (const [output, offline, removed] of [
    [response(), undefined, false],
    [response(true), "a", false],
    [response(true, true), "a", true],
    [bothDenied(response(true, true)), "both", true],
  ] as const) {
    const read = (s: string) => probeResult(s, uid, offline, removed);
    const fields = {
      rounds: offline ? "3" : "1",
      a_other_down: "0",
      b_other_down: "0",
    };
    expect(read(output)).toMatchObject(fields);
    for (const [key, value] of Object.entries(fields)) {
      const line = "INSTRUMENTATION_RESULT: " + key + "=" + value + "\r\n";
      expect(() => read(output.replace(line, ""))).toThrow();
      expect(() => read(line + output)).toThrow();
      const wrong = key === "rounds" && !offline ? "3" : "1";
      const changed = output.replace(key + "=" + value, key + "=" + wrong);
      expect(() => read(changed)).toThrow();
    }
  }
});

test("distinguish silent packet loss from an unreachable reservation", () => {
  for (const args of [
    [false, false],
    [true, false],
    [true, true],
  ] as const) {
    const result = response(...args);
    expect(
      probeResult(result, uid, args[0] ? "a" : undefined, args[1]).uid,
    ).toBe(uid);
    for (const wrong of [
      result.replace("dns_b6=OK", "dns_b6=DOWN"),
      result.replace(": b6=OK", ": b6=DOWN"),
      result.replace("uid=10156", "uid=1000"),
      result.replace("CODE: -1", "CODE: 0"),
      result.replace(/: a_timeout=\d/, ": a_timeout=5"),
      result.replace(/: dns_a_timeout=\d/, ": dns_a_timeout=1"),
      result.replace(/: a_no_route=\d/, ": a_no_route=1"),
      result.replace(/: dns_a_no_route=\d/, ": dns_a_no_route=1"),
      "INSTRUMENTATION_RESULT: result=FAIL\n" + result,
      "INSTRUMENTATION_FAILED: test\n" + result,
      "INSTRUMENTATION_ABORTED: test\n" + result,
      "INSTRUMENTATION_CODE: 0\n" + result,
      "INSTRUMENTATION_RESULT: uid=bogus\n" + result,
    ])
      expect(() =>
        probeResult(wrong, uid, args[0] ? "a" : undefined, args[1]),
      ).toThrow();
  }
  expect(() => probeResult(response(true, false), uid, "a", true)).toThrow();
  expect(() => probeResult(response(true, true), uid, "a", false)).toThrow();
});

test("keep only bounded schema fields and redact host diagnostics", async () => {
  const extra = "INSTRUMENTATION_RESULT: debug=fixture-value\n";
  expect(
    JSON.stringify(probeResult(extra + response(), uid, undefined, false)),
  ).not.toContain("fixture-value");
  const dir = mkdtempSync(join(tmpdir(), "jesus-log-"));
  const path = join(dir, "fixture.log");
  const lines = [
    "PrivateKey",
    "preshared_key",
    "Bearer",
    "ADB public key",
    "secret",
    "authorization",
    "password",
    "cookie",
    "token",
  ].map((k) => k + "=fixture-value");
  log(path, "x".repeat(200000) + "\n" + lines.join("\n") + "\nend");
  const text = readFileSync(path, "utf8");
  expect(text.length).toBeLessThanOrEqual(128 * 1024);
  expect(text.endsWith("end")).toBe(true);
  expect(text).not.toContain("fixture-value");
  const stream = new ReadableStream<Uint8Array>({
    start(c) {
      for (const chunk of ["a", "0123456789", "b"])
        c.enqueue(Buffer.from(chunk));
      c.close();
    },
  });
  const got = await tail(stream, 4);
  expect(got.bytes.toString()).toBe("789b");
  expect(got.truncated).toBe(true);
  mkdirSync(join(dir, ".android"));
  for (const file of [
    ".android/adbkey",
    ".android/adbkey.pub",
    ".emulator_console_auth_token",
  ])
    writeFileSync(join(dir, file), "fixture");
  removeAuth(dir);
  removeAuth(dir);
  expect(existsSync(join(dir, ".android/adbkey"))).toBe(false);
  expect(existsSync(join(dir, ".android/adbkey.pub"))).toBe(false);
  expect(existsSync(join(dir, ".emulator_console_auth_token"))).toBe(false);
  expect(existsSync(path)).toBe(true);
});

test("only accept complete Android Keystore and profile test evidence", () => {
  const output = [
    "INSTRUMENTATION_RESULT: result=PASS",
    "INSTRUMENTATION_RESULT: provider=AndroidOpenSSL",
    "INSTRUMENTATION_RESULT: sdk=37",
    "INSTRUMENTATION_RESULT: hardlink=store_rejected",
    "INSTRUMENTATION_RESULT: passed=imports,identity,collisions,defaults,resolver,reserve,toggle,roundtrip,atrest,binding,tampering,invalid,interrupted,bounds,removal,logs",
    "INSTRUMENTATION_CODE: -1",
  ].join("\r\n");
  const events: object[] = [];
  const record = (_: string, data?: object) => events.push(data!);
  profileResult(output, record);
  expect(events).toHaveLength(1);
  expect(events[0]).toMatchObject({
    provider: "AndroidOpenSSL",
    store: "AndroidKeyStore",
    backend: "fake",
  });
  for (const bad of [
    output.replace("atrest,", ""),
    output.replace("store_rejected", "unknown"),
    output.replace("sdk=37", "sdk=35"),
    output.replace("PASS", "FAIL"),
    output.replace("CODE: -1", "CODE: 0"),
  ])
    expect(() => profileResult(bad, record)).toThrow();
  expect(() =>
    profileResult(
      "sensitive\nINSTRUMENTATION_RESULT: failed=tampering\nINSTRUMENTATION_RESULT: line=117\nINSTRUMENTATION_CODE: 0",
      record,
    ),
  ).toThrow(/^Android profile tests failed at tampering line 117$/);
  expect(events).toHaveLength(1);
});

test("removing the default must block B immediately and leave A healthy", () => {
  const evidence = response()
    .replace("rounds=1", "rounds=3")
    .replaceAll(/b([46])=OK/g, "b$1=DOWN")
    .replace("dns_b_no_route=0", "dns_b_no_route=2")
    .replace(": b_no_route=0", ": b_no_route=6");
  const read = (s: string) => probeResult(s, uid, "b", true);
  expect(read(evidence).b_no_route).toBe("6");
  for (const bad of [
    "dns_b_no_route=2",
    "b_no_route=6",
    "a4=OK",
    "dns_a6=OK",
    "dns_b4=DOWN",
    "b6=DOWN",
    "dns_b_timeout=0",
    "b_timeout=0",
  ])
    expect(() => read(evidence.replace(bad, ""))).toThrow();
  expect(() => read(response())).toThrow();
});

test("silent default peer times out on both families while split traffic continues", () => {
  const evidence = response()
    .replace("rounds=1", "rounds=3")
    .replaceAll(/b([46])=OK/g, "b$1=DOWN")
    .replace("dns_b_timeout=0", "dns_b_timeout=2")
    .replace(": b_timeout=0", ": b_timeout=6");
  const read = (s: string) => probeResult(s, uid, "b", false);
  expect(read(evidence).b_timeout).toBe("6");
  expect(() => probeResult(evidence, uid, "b", true)).toThrow();
  for (const invalid of [
    "dns_b_timeout=2",
    ": b_timeout=6",
    "dns_b_no_route=0",
    ": b_no_route=0",
    "dns_a_timeout=0",
    ": a_timeout=0",
    "dns_a4=OK",
    ": a6=OK",
    ": b4=DOWN",
    "dns_b6=DOWN",
  ])
    expect(() => read(evidence.replace(invalid, ""))).toThrow();
});

const users = { user: 10, ownerUid: 10156, otherUid: 1010156 };

function bothDenied(result: string) {
  return result
    .replace(/b([46])=OK/g, "b$1=DOWN")
    .replace(": b_no_route=0", ": b_no_route=6")
    .replace(": dns_b_no_route=0", ": dns_b_no_route=2");
}

test("require all route rejections with both grants revoked", () => {
  const denied = bothDenied(response(true, true));
  const read = (output: string) => probeResult(output, uid, "both", true);
  expect(read(denied).result).toBe("PASS");
  expect(() => probeResult(denied, uid, "both", false)).toThrow();
  for (const prefix of ["", "dns_"])
    for (const peer of ["a", "b"]) {
      for (const suffix of ["4", "6", "_no_route", "_timeout"]) {
        const field = "INSTRUMENTATION_RESULT: " + prefix + peer + suffix + "=";
        const missing = denied
          .split("\r\n")
          .filter((line) => !line.startsWith(field))
          .join("\r\n");
        expect(() => read(missing)).toThrow("Unexpected probe result");
      }
    }
});

async function multiUserTrial(
  fault = "",
  identities = users,
  calls: string[] = [],
) {
  const phases: string[] = [];
  const totals = { a: 0, b: 0 };
  let swapped = false;
  let revoked = false;
  let instrumented = 0;
  const peer = (id: "a" | "b") => ({
    state: "up",
    last_handshake_unix:
      fault === "coldPeer" && !instrumented
        ? 0
        : fault === "peerReset" && swapped
          ? 11
          : 10,
    requests_v4: totals[id] * 3,
    requests_v6: totals[id] * 3,
    dns_v4: totals[id],
    dns_v6:
      totals[id] + Number(fault === "leak" && id === "b" && instrumented === 1),
    private: "omit-this",
  });
  await testUserRoutes(
    identities,
    async (args, ms) => {
      const secondary = instrumented % 2 === 1;
      const user = secondary ? 10 : 0;
      const allowed = secondary === swapped ? "a" : "b";
      expect(args).toEqual([
        "shell",
        "am instrument --user " +
          user +
          " -w -r -e scenario " +
          (revoked ? "denied-all" : "down-" + (allowed === "a" ? "b" : "a")) +
          " org.jesusos.wgprobe/.Probe",
      ]);
      expect(ms).toBe(35000);
      instrumented++;
      if (!revoked) totals[allowed]++;
      const result = response(true, fault !== "timeout").replace(
        "uid=" + uid,
        "uid=" +
          (secondary && fault !== "uid" ? users.otherUid : users.ownerUid),
      );
      if (revoked) {
        if (fault === "grantLeak") totals[allowed]++;
        if (fault === "oneAllowed") return result;
        calls.push("probe " + user);
        const blocked = bothDenied(result);
        if (fault === "revokedTimeout" && secondary)
          return blocked.replace(": a_timeout=0", ": a_timeout=1");
        if (fault === "revokedDns")
          return blocked.replace("dns_b_no_route=2", "dns_b_no_route=1");
        return blocked;
      }
      if (allowed === "b") return result;
      return result.replace(
        /(: (?:dns_)?)([ab])([46_])/g,
        (_, prefix, id, suffix) => prefix + (id === "a" ? "b" : "a") + suffix,
      );
    },
    async (op) => {
      if (revoked || op === "users-revoke 10") calls.push(op);
      if (
        fault === "afterProbe" &&
        op === "users-denied 10" &&
        instrumented === 4
      )
        throw Error("Lost final denial check");
      if (op === "users-revoke 10") {
        expect(instrumented).toBe(2);
        expect(revoked || swapped).toBe(false);
        revoked = true;
        return fault === "revoke" ? "unexpected" : "";
      }
      if (op === "users-grant 10") {
        expect(instrumented).toBe(4);
        expect(revoked).toBe(true);
        revoked = false;
        swapped = true;
        return fault === "grant" ? "unexpected" : "";
      }
      expect(op).toBe(
        revoked
          ? "users-denied 10"
          : swapped
            ? "users-swapped 10"
            : "users-stats 10",
      );
      if (fault === "json") return "omit-this";
      return JSON.stringify(
        (["a", "b"] as const).map((id, i) => ({
          ID: id,
          Index:
            100 +
            i +
            Number(
              (fault === "index" && swapped) ||
                (fault === "replaced" && revoked),
            ),
          Handshake: fault !== "handshake",
          HandshakeTime:
            fault === "coldKernel" && !instrumented
              ? 0
              : (fault === "rekey" && swapped) ||
                  (fault === "earlyRekey" && instrumented)
                ? 11
                : 10,
          RX:
            fault === "stalled" || (fault === "reset" && swapped)
              ? 0
              : totals[id] * 100,
          TX: totals[id] * 50,
          private: "omit-this",
        })),
      );
    },
    () => ({
      running: true,
      shared_address: fault === "shared",
      updated_at: new Date(Date.now() + 100).toISOString(),
      a: peer("a"),
      b: peer("b"),
    }),
    (step, data) => {
      if (step === "WireGuard user baseline") {
        expect(instrumented).toBe(0);
        expect(data).toEqual({
          peers: ["a", "b"].map((id) => ({
            id,
            handshake: 10,
            requests_v4: 0,
            requests_v6: 0,
            dns_v4: 0,
            dns_v6: 0,
          })),
        });
        return;
      }
      const expected = revoked
        ? "WireGuard user denied"
        : "WireGuard user traffic";
      const failed =
        [
          "uid",
          "timeout",
          "oneAllowed",
          "revokedTimeout",
          "revokedDns",
        ].includes(fault) && step.endsWith("failed");
      expect(step).toBe(expected + (failed ? " failed" : ""));
      expect(JSON.stringify(data)).not.toContain("omit-this");
      const event = data as {
        user: number;
        allowed: string | null;
        denied: string;
      };
      if (revoked) {
        expect(event.allowed).toBeNull();
        expect(event.denied).toBe("both");
      }
      phases.push(event.user + ":" + (event.allowed ?? "neither"));
    },
  );
  return phases;
}

test("verify denial around each app and withhold grants on a lost final check", async () => {
  const timeline = [
    "users-revoke 10",
    "users-denied 10",
    "probe 0",
    "users-denied 10",
    "users-denied 10",
    "probe 10",
    "users-denied 10",
  ];
  const success: string[] = [];
  await multiUserTrial("", users, success);
  expect(success).toEqual([...timeline, "users-grant 10"]);
  const interrupted: string[] = [];
  await expect(
    multiUserTrial("afterProbe", users, interrupted),
  ).rejects.toThrow("Lost final denial check");
  expect(interrupted).toEqual(timeline);
});

test("both ordinary UIDs change access while the same interfaces stay live", async () => {
  expect(await multiUserTrial()).toEqual([
    "0:a",
    "10:b",
    "0:neither",
    "10:neither",
    "0:b",
    "10:a",
  ]);
});

test("reject unrelated users, dropped evidence, extra DNS traffic and replaced interfaces", async () => {
  for (const invalid of [
    { user: 0 },
    { user: 100 },
    { otherUid: 10156 },
    { ownerUid: 1000, otherUid: 1001000 },
  ])
    await expect(multiUserTrial("", { ...users, ...invalid })).rejects.toThrow(
      "Unexpected probe users",
    );
  for (const [fault, reason] of Object.entries({
    leak: "Unexpected peer traffic",
    uid: "Unexpected probe result",
    timeout: "Unexpected probe result",
    index: "Unverified kernel",
    reset: "Invalid kernel counters a",
    rekey: "Kernel handshake changed a",
    earlyRekey: "Kernel handshake changed a",
    peerReset: "Peer handshake changed a",
    handshake: "Missing kernel handshake a",
    coldKernel: "Missing kernel handshake a",
    coldPeer: "Peer unavailable a",
    stalled: "No authenticated",
    json: "Invalid kernel",
    shared: "separate live peers",
    revoke: "Unexpected grant change",
    grant: "Unexpected grant change",
    grantLeak: "Unexpected peer traffic",
    replaced: "Unverified kernel",
    oneAllowed: "Unexpected probe result",
    revokedTimeout: "Unexpected probe result",
    revokedDns: "Unexpected probe result",
  }))
    await expect(multiUserTrial(fault)).rejects.toThrow(reason);
});

test("a lost setup reply leaves cleanup unverified without repeating a writer", async () => {
  for (const config of [users, undefined]) {
    const ops: string[] = [];
    const errors: string[] = [];
    const session = interfaceSession(async (op) => {
      ops.push(op);
      throw Error("lost");
    }, config);
    await expect(session.start()).rejects.toThrow("lost");
    await expect(session.start()).rejects.toThrow("already attempted");
    await session.close(errors);
    expect(errors).toEqual(["unconfirmed interface change"]);
    expect(ops).toEqual([config ? "users-init 10" : "init"]);
  }
});

test("acknowledged interface setup gets exactly one cleanup attempt", async () => {
  for (const result of ["", "bad", "lost"]) {
    const ops: string[] = [];
    const errors: string[] = [];
    const session = interfaceSession(async (op) => {
      ops.push(op);
      if (op === "users-init 10") return "ready";
      if (result === "lost") throw Error("timeout");
      return result;
    }, users);
    await session.start();
    await session.close(errors);
    await session.close(errors);
    expect(ops).toEqual(["users-init 10", "users-cleanup 10"]);
    expect(errors).toEqual(
      result === "lost"
        ? ["interfaces"]
        : result
          ? ["unexpected cleanup reply"]
          : [],
    );
  }
});

test("never race a lost grant swap or restart with cleanup", async () => {
  for (const op of ["users-revoke 10", "users-grant 10", "stop-b", "start-a"]) {
    const ops: string[] = [];
    const errors: string[] = [];
    const session = interfaceSession(
      async (phase) => {
        ops.push(phase);
        if (phase === op) throw Error("reply lost");
        return "ready";
      },
      op.startsWith("users") ? users : undefined,
    );
    await session.start();
    await expect(session.change(op)).rejects.toThrow("reply lost");
    await session.close(errors);
    expect(ops).toHaveLength(2);
    expect(errors).toEqual(["unconfirmed interface change"]);
  }
});
