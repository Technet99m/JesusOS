import type { ProbeUsers } from "./profile-users";
import { checkLineageShell, GuestIdentityError } from "./identity";
import { AdbFailure, service, type Env } from "./host";
import { join } from "node:path";
import {
  readFileSync,
  renameSync,
  writeFileSync,
  existsSync,
  unlinkSync,
} from "node:fs";

type Command = (
  args: string[],
  ms?: number,
  input?: Uint8Array,
) => Promise<string>;
type RecordStep = (step: string, data?: object) => void;

// The guest journals its own setup. A lost acknowledgement can mean setup
// is still running or it refused an existing resource. Do not race it with
// another writer. Mark teardown unverified and discard the disposable guest.
export function interfaceSession(
  invoke: (op: string) => Promise<string>,
  users?: ProbeUsers,
) {
  if (users) checkProbeUsers(users);
  let state: "idle" | "uncertain" | "ready" | "closed" = "idle";
  return {
    async start() {
      if (state !== "idle") throw Error("Interface setup already attempted");
      state = "uncertain";
      const init = await invoke(users ? "users-init " + users.user : "init");
      state = "ready";
      return init;
    },
    async change(op: string) {
      if (state !== "ready") throw Error("Interfaces unavailable");
      state = "uncertain";
      const reply = await invoke(op);
      if (reply !== "") throw Error("Unexpected interface change reply");
      state = "ready";
      return reply;
    },
    async close(errors: string[]) {
      if (state === "uncertain") errors.push("unconfirmed interface change");
      const cleanup = state === "ready";
      state = "closed";
      if (cleanup) {
        try {
          const reply = await invoke(
            users ? "users-cleanup " + users.user : "cleanup",
          );
          if (reply !== "") errors.push("unexpected cleanup reply");
        } catch {
          errors.push("interfaces");
        }
      }
    },
  };
}

type DropSample = { state: string; dropped_datagrams: number };

type DropCounts = Record<"a" | "b", number>;

export function dropCounts(
  snapshot: Record<"a" | "b", DropSample>,
  silent: "a" | "b",
): DropCounts {
  for (const id of ["a", "b"] as const) {
    const sample = snapshot[id];
    if (
      sample.state !== (id === silent ? "dropped" : "up") ||
      !Number.isSafeInteger(sample.dropped_datagrams) ||
      sample.dropped_datagrams < 0
    )
      throw Error("Invalid WireGuard drop evidence");
  }
  return { a: snapshot.a.dropped_datagrams, b: snapshot.b.dropped_datagrams };
}

// Require a new discard after the listener acknowledges the drop command.
// These are raw, unauthenticated loopback datagrams, potentially keepalives.
export function checkDropWindow(
  before: DropCounts,
  after: DropCounts,
  silent: "a" | "b",
) {
  const active = silent === "a" ? "b" : "a";
  if (after[silent] <= before[silent] || after[active] !== before[active])
    throw Error("Unexpected WireGuard drop count");
}

// Only used after two identity checks on an owned, freshly wiped userdebug guest.
// The unprivileged probe APK never receives the helper, test keys or shell access.
export async function testWireGuard(
  dir: string,
  home: string,
  command: Command,
  record: RecordStep,
  env: Env,
  boot?: string,
  users?: ProbeUsers,
) {
  const path = join(home, "wireguard");
  const guest = "/data/local/tmp/jesus-wg-test";
  const shell = (line: string) => command(["shell", line]);
  const status = () =>
    JSON.parse(readFileSync(join(path, "status.json"), "utf8"));
  async function waitFor(id: "a" | "b", state: "up" | "dropped") {
    for (let i = 0; i < 50; i++) {
      if (!peer.running()) throw Error("WireGuard fixture exited");
      if (existsSync(join(path, "status.json"))) {
        const current = status();
        if (
          current.running &&
          current[id].state === state &&
          current[id === "a" ? "b" : "a"].state === "up"
        )
          return current;
      }
      await Bun.sleep(200);
    }
    throw Error("WireGuard peer did not reach " + state);
  }
  async function change(id: "a" | "b", action: "drop" | "up") {
    writeFileSync(join(path, "pending"), action + "-" + id);
    renameSync(join(path, "pending"), join(path, "control"));
    return waitFor(id, action === "drop" ? "dropped" : "up");
  }
  if ((await shell("getprop ro.build.type")) !== "userdebug")
    throw Error("Requires userdebug");
  // In the two-user experiment both installations precede the debug bridge.
  if (users) {
    checkProbeUsers(users);
    if (!boot) throw Error("Missing boot identity");
  } else {
    const installed = await command(
      ["install", "-t", join(dir, "ProbeApp.apk")],
      60000,
    );
    if (!/^Success$/m.test(installed))
      throw Error("WireGuard probe installation failed");
  }
  const hashes: Record<string, string> = {};
  for (const name of ["peers", "probe", "ProbeApp.apk", "ProfileTests.apk"])
    hashes[name] = new Bun.CryptoHasher("sha256")
      .update(readFileSync(join(dir, name)))
      .digest("hex");
  record("WireGuard fixture SHA-256", hashes);
  const peer = service(
    env,
    [join(dir, "peers"), "-dir", path, "-timeout", "5m"],
    join(home, "peers.log"),
  );
  let trusted = true,
    created = false,
    removed: "a" | "b" | undefined,
    root = false,
    success = false;
  let input: Buffer | undefined;
  const invoke = (op: string) =>
    command(["shell", "-T", "cd " + guest + " && ./probe " + op], 15000, input);
  const interfaces = interfaceSession(invoke, users);
  async function bridge(uid: string) {
    for (let i = 0; i < 30; i++) {
      await Bun.sleep(500);
      try {
        if ((await command(["shell", "id -u"], 2000)) === uid) return;
      } catch (error) {
        if (!(error instanceof AdbFailure)) throw error;
        /* guest adbd restarts */
      }
    }
    throw Error("Debug bridge did not reach expected UID");
  }
  try {
    await waitFor("a", "up");
    root = true;
    const reply = await command(["root"]);
    if (/disabled|cannot|denied|not allowed|refused/i.test(reply))
      throw Error("Guest does not allow the userdebug root bridge");
    await bridge("0");
    if (boot) {
      trusted = false;
      try {
        await checkLineageShell(command, boot, 0);
      } catch {
        throw new GuestIdentityError("Cannot verify rooted guest");
      }
      trusted = true;
    }
    if ((await shell("getenforce")) !== "Enforcing")
      throw Error("Expected enforcing guest");
    const domain = await shell("id -Z");
    if (!/^u:r:[a-z0-9_]+:s0$/.test(domain))
      throw Error("Unexpected debug bridge domain");
    record("WireGuard debug bridge", { domain, globalPolicy: "Enforcing" });
    await shell("mkdir -m 700 " + guest);
    created = true;
    await command(["push", join(dir, "probe"), guest + "/probe"]);
    await shell("chmod 700 " + guest + "/probe");
    // Stats and cleanup authenticate both devices with the same ephemeral
    // keys. Keep one buffer for stdin and remove the staging files promptly.
    const parts: Buffer[] = [];
    try {
      for (const name of ["client-a.conf", "client-b.conf"]) {
        const file = join(path, name);
        parts.push(readFileSync(file));
        unlinkSync(file);
      }
      input = Buffer.concat([parts[0], Buffer.from([0]), parts[1]]);
    } finally {
      for (const part of parts) part.fill(0);
    }
    const init = await interfaces.start();
    if (users) {
      if (init !== "ready owner=" + users.ownerUid + " other=" + users.otherUid)
        throw Error("Kernel helper resolved different application UIDs");
      // Let the first five-second keepalive interval elapse before taking
      // the session baseline. No traffic, route changes or reconnect retries
      // are issued by the runner during this startup window.
      await Bun.sleep(6000);
      await testUserRoutes(
        users,
        command,
        (op) =>
          op.startsWith("users-revoke ") || op.startsWith("users-grant ")
            ? interfaces.change(op)
            : invoke(op),
        status,
        record,
      );
      success = true;
      return;
    }
    const uid = init.match(/^ready uid=(1\d{4})$/)?.[1];
    if (!uid) throw Error("Missing application UID");

    record("WireGuard interfaces", { uid, mode: "kernel userdebug fixture" });
    let previous: ReturnType<typeof status> | undefined;
    async function phase(
      name: string,
      offline?: "a" | "b",
      restarted?: "a" | "b",
    ) {
      const dropping = offline && !removed ? offline : undefined;
      const start = dropping
        ? dropCounts(await change(dropping, "drop"), dropping)
        : undefined;
      if (dropping)
        record("WireGuard drop started", {
          peer: dropping,
          counts: start,
        });
      const output = await command(
        [
          "shell",
          "am instrument -w -r -e scenario " +
            probeScenario(offline, !!removed) +
            " org.jesusos.wgprobe/.Probe",
        ],
        35000,
      );
      const values = probeResult(output, uid!, offline, !!removed, (values) =>
        record("WireGuard " + name + " failed", { values }),
      );
      const counters: {
        ID: string;
        Index: number;
        Handshake: boolean;
        HandshakeTime: number;
        RX: number;
        TX: number;
      }[] = JSON.parse(
        await invoke(
          removed === "a" ? "stats-b" : removed === "b" ? "stats-a" : "stats",
        ),
      );
      if (
        counters.map((p) => p.ID).join() !==
        (removed === "a" ? "b" : removed === "b" ? "a" : "a,b")
      )
        throw Error("Missing kernel interfaces");
      record("WireGuard " + name, { values, counters });
      for (const row of counters)
        if (!row.Handshake || row.TX <= 0 || row.RX <= 0)
          throw Error("No authenticated traffic");
      const end = Date.now();
      for (let i = 0; i < 50 && Date.parse(status().updated_at) <= end; i++)
        await Bun.sleep(200);
      const current = status();
      if (Date.parse(current.updated_at) <= end || !current.running)
        throw Error("Stale WireGuard evidence");
      if (dropping && start)
        checkDropWindow(start, dropCounts(current, dropping), dropping);
      for (const id of ["a", "b"]) {
        const p = current[id],
          old = previous?.[id];
        if (!p.last_handshake_unix) throw Error("Missing peer handshake");
        checkPeerTraffic(old, p, offline === id ? 0 : offline ? 3 : 1);
        if (
          old &&
          id === restarted &&
          !(p.last_handshake_unix > old.last_handshake_unix)
        )
          throw Error(id + " peer handshake did not advance");
        if (
          old &&
          id !== restarted &&
          old.last_handshake_unix !== p.last_handshake_unix
        )
          throw Error(id + " handshake changed");
      }
      previous = current;
      record("WireGuard peer evidence", { a: current.a, b: current.b });
      return counters;
    }
    const before = await phase("both");
    const during = await phase("peer A offline", "a");
    if (
      during[0].RX !== before[0].RX ||
      during[1].RX <= before[1].RX ||
      during[1].TX <= before[1].TX
    )
      throw Error("No progress on B");
    await interfaces.change("stop-a");
    removed = "a";
    const [remaining] = await phase("A removed", "a");
    if (remaining.RX <= during[1].RX || remaining.Index !== before[1].Index)
      throw Error("B stalled while A stopped");
    await change("a", "up");
    await interfaces.change("start-a");
    removed = undefined;
    const after = await phase("recovery", undefined, "a");
    if (
      after[0].Index === before[0].Index ||
      after[0].HandshakeTime <= before[0].HandshakeTime ||
      after[1].RX <= remaining.RX ||
      after[1].Index !== before[1].Index ||
      after[1].HandshakeTime !== before[1].HandshakeTime
    )
      throw Error("Missing recovery traffic");
    const silent = await phase("peer B offline", "b");
    if (
      silent[1].RX !== after[1].RX ||
      silent[0].RX <= after[0].RX ||
      silent[0].TX <= after[0].TX ||
      silent.some((row, i) => row.Index !== after[i].Index)
    )
      throw Error("Unexpected traffic during default tunnel outage");
    await interfaces.change("stop-b");
    removed = "b";
    const [split] = await phase("B removed", "b");
    if (
      split.Index !== after[0].Index ||
      split.RX <= silent[0].RX ||
      split.TX <= silent[0].TX
    )
      throw Error("A stalled while B stopped");
    await change("b", "up");
    await interfaces.change("start-b");
    removed = undefined;
    const recovered = await phase("B recovery", undefined, "b");
    if (
      recovered[1].Index === after[1].Index ||
      recovered[1].HandshakeTime <= after[1].HandshakeTime ||
      recovered[0].Index !== split.Index ||
      recovered[0].HandshakeTime !== after[0].HandshakeTime ||
      recovered[0].RX <= split.RX
    )
      throw Error("Missing default tunnel recovery");
    success = true;
  } finally {
    const errors: string[] = [];
    if (trusted) await interfaces.close(errors);
    else errors.push("guest identity unconfirmed");
    input?.fill(0);
    if (created)
      await shell(
        "cd " + guest + " && rm probe && cd .. && rmdir jesus-wg-test",
      ).catch(() => errors.push("helper"));
    if (root && trusted)
      // The bridge can drop its connection before acknowledging the restart.
      await command(["unroot"]).catch(() => undefined);
    if (root && trusted)
      await bridge("2000").catch(() => errors.push("unroot"));
    await peer.stop().catch(() => errors.push("peers"));
    for (const file of ["client-a.conf", "client-b.conf"]) {
      const key = join(path, file);
      try {
        if (existsSync(key)) unlinkSync(key);
      } catch {
        errors.push("fixture file");
      }
    }
    record("WireGuard cleanup", { errors });
    if (success && errors.length) throw Error("WireGuard teardown incomplete");
  }
}

export async function profileTests(
  dir: string,
  command: Command,
  record: RecordStep,
) {
  if (
    !/^Success$/m.test(
      await command(["install", "-t", join(dir, "ProfileTests.apk")], 60000),
    )
  )
    throw Error("Profile tests installation failed");
  const output = await command(
    [
      "shell",
      "am instrument -w -r org.jesusos.profiletests/org.jesusos.wireguard.ProfileTests",
    ],
    60000,
  );
  profileResult(output, record);
}

export function profileResult(output: string, record: RecordStep) {
  const prefix = "INSTRUMENTATION_RESULT: ";
  const lines = output.split(/\r?\n/);
  const cases =
    "imports,identity,collisions,defaults,resolver,reserve,toggle,roundtrip,atrest,binding,tampering,invalid,interrupted,bounds,removal,logs";
  const hardlink = output.match(
    /^INSTRUMENTATION_RESULT: hardlink=(EACCES|EPERM|store_rejected)\r?$/m,
  )?.[1];
  const provider = output.match(
    /^INSTRUMENTATION_RESULT: provider=([A-Za-z0-9_.-]{1,40})\r?$/m,
  )?.[1];
  if (
    !provider ||
    !hardlink ||
    lines.at(-1) !== "INSTRUMENTATION_CODE: -1" ||
    !["sdk=37", "result=PASS", "passed=" + cases].every((v) =>
      lines.includes(prefix + v),
    ) ||
    lines.some(
      (v) =>
        v.startsWith("INSTRUMENTATION_FAILED") || v === prefix + "result=FAIL",
    )
  ) {
    const stage = ["setup", ...cases.split(",")].find((v) =>
      lines.includes(prefix + "failed=" + v),
    );
    const line = output.match(
      /^INSTRUMENTATION_RESULT: line=(\d{1,5})\r?$/m,
    )?.[1];
    throw Error(
      "Android profile tests failed at " +
        (stage ?? "unknown") +
        " line " +
        (line ?? "unknown"),
    );
  }
  record("Android profile policy", {
    provider,
    hardlink,
    backend: "fake",
    store: "AndroidKeyStore",
    passed: cases.split(","),
  });
}

export function probeScenario(
  offline: "a" | "b" | undefined,
  removed: boolean,
) {
  if (!offline) {
    if (removed) throw Error("Missing removed peer");
    return "normal";
  }
  return (removed ? "down-" : "silent-") + offline;
}

// Only publish the fixed schema. Neither failed instrumentation nor a malformed
// result can add arbitrary text to the evidence or hide an earlier failure.
export function probeResult(
  output: string,
  uid: string,
  offline: "a" | "b" | "both" | undefined,
  removed: boolean,
  failure?: (values: Record<string, string>) => void,
) {
  const lines = output.split(/\r?\n/);
  const values: Record<string, string> = {};
  for (const [_, key, value] of output.matchAll(
    /^INSTRUMENTATION_RESULT: (uid|result|rounds|[ab]_other_down|(?:dns_)?[ab](?:[46]|_timeout|_no_route))=([^\r\n]*)\r?$/gm,
  )) {
    if (
      key in values ||
      !/^(OK|DOWN|OTHER_DOWN|ERROR|PASS|FAIL|\d{1,10})$/.test(value)
    )
      throw Error("Invalid or duplicate probe result");
    values[key] = value;
  }
  const validPeer = (id: "a" | "b") => {
    const down = offline === "both" || id === offline;
    const expected = down ? "DOWN" : "OK";
    const silent = down && !removed;
    const unreachable = down && removed;
    return (
      values[id + "_other_down"] === "0" &&
      values[id + "_timeout"] === (silent ? "6" : "0") &&
      values[id + "_no_route"] === (unreachable ? "6" : "0") &&
      values["dns_" + id + "_timeout"] === (silent ? "2" : "0") &&
      values["dns_" + id + "_no_route"] === (unreachable ? "2" : "0") &&
      ["4", "6"].every(
        (family) =>
          values[id + family] === expected &&
          values["dns_" + id + family] === expected,
      )
    );
  };
  if (
    lines.at(-1) !== "INSTRUMENTATION_CODE: -1" ||
    lines
      .slice(0, -1)
      .some((line) => /^INSTRUMENTATION_(FAILED|ABORTED|CODE)/.test(line)) ||
    values.uid !== uid ||
    values.result !== "PASS" ||
    values.rounds !== (offline ? "3" : "1") ||
    (removed && !offline) ||
    (offline === "both" && !removed) ||
    !validPeer("a") ||
    !validPeer("b")
  ) {
    failure?.(values);
    throw Error("Unexpected probe result");
  }

  return values;
}

function checkProbeUsers({ user, ownerUid, otherUid }: ProbeUsers) {
  if (
    !Number.isInteger(user) ||
    user < 10 ||
    user > 99 ||
    !Number.isInteger(ownerUid) ||
    ownerUid < 10000 ||
    ownerUid > 19999 ||
    otherUid !== user * 100000 + ownerUid
  )
    throw Error("Unexpected probe users");
}

const peerFields = ["requests_v4", "requests_v6", "dns_v4", "dns_v6"] as const;
type Traffic = Record<(typeof peerFields)[number], number>;

// One request per family per HTTP round and a single DNS round. Surplus
// deliveries can indicate a retry even when the last reply was successful.
export function checkPeerTraffic(
  previous: Traffic | undefined,
  current: Traffic,
  rounds: 0 | 1 | 3,
) {
  for (const field of peerFields) {
    const before = previous === undefined ? 0 : previous[field];
    const expected = field.startsWith("dns") ? Math.min(1, rounds) : rounds;
    if (
      !Number.isSafeInteger(before) ||
      before < 0 ||
      !Number.isSafeInteger(current[field]) ||
      current[field] - before !== expected
    )
      throw Error("Unexpected peer traffic for " + field);
  }
}

type PeerSnapshot = Record<
  "a" | "b",
  Traffic & { state: string; last_handshake_unix: number }
> & {
  updated_at: string;
  running: boolean;
  shared_address: boolean;
};

// Sample once per app invocation. Keepalives change byte counters on idle links,
// so only the two HTTP listeners and the two DNS listeners can prove isolation.
export async function testUserRoutes(
  users: ProbeUsers,
  command: Command,
  invoke: (op: string) => Promise<string>,
  status: () => PeerSnapshot,
  record: RecordStep,
) {
  checkProbeUsers(users);
  const ids = ["a", "b"] as const;
  const indexes = new Map<string, number>();
  const observed = { a: 0, b: 0 };
  const peerSessions = new Map<string, number>();
  const previous = new Map<
    string,
    { rx: number; tx: number; handshake: number }
  >();
  // Each down-* scenario runs three HTTP rounds and one direct DNS round.
  // Compare cumulative totals from fresh peers, including the denied peer.
  async function evidence() {
    const end = Date.now();
    for (let attempt = 0; attempt < 50; attempt++) {
      const current = status();
      if (!current.running || current.shared_address !== false)
        throw Error("Expected separate live peers");
      const updated = Date.parse(current.updated_at);
      if (updated > end && updated <= Date.now() + 1000) return current;
      await Bun.sleep(200);
    }
    throw Error("Stale peer evidence");
  }
  function checkPeers(snapshot: PeerSnapshot) {
    for (const id of ids) {
      const peer = snapshot[id];
      if (
        peer.state !== "up" ||
        !Number.isSafeInteger(peer.last_handshake_unix) ||
        peer.last_handshake_unix <= 0
      )
        throw Error("Peer unavailable " + id);
      if (
        peerSessions.has(id) &&
        peerSessions.get(id) !== peer.last_handshake_unix
      )
        throw Error("Peer handshake changed " + id);
      peerSessions.set(id, peer.last_handshake_unix);
      for (const field of peerFields) {
        const expected = observed[id] * (field.startsWith("dns") ? 1 : 3);
        if (peer[field] !== expected)
          throw Error("Unexpected peer traffic for " + id + " " + field);
      }
    }
    return ids.map((id) => ({
      id,
      handshake: snapshot[id].last_handshake_unix,
      ...Object.fromEntries(
        peerFields.map((field) => [field, snapshot[id][field]]),
      ),
    }));
  }
  async function counters(phase: "stats" | "denied" | "swapped") {
    const raw = await invoke("users-" + phase + " " + users.user);
    let rows;
    try {
      rows = JSON.parse(raw);
    } catch {
      throw Error("Invalid kernel evidence");
    }
    if (!Array.isArray(rows) || rows.length !== 2)
      throw Error("Missing kernel interfaces");
    return ids.map((id, i) => {
      const row = rows[i];
      const prior = previous.get(id);
      if (
        row?.ID !== id ||
        !Number.isSafeInteger(row.Index) ||
        row.Index <= 0 ||
        (indexes.has(id)
          ? indexes.get(id) !== row.Index
          : [...indexes.values()].includes(row.Index))
      )
        throw Error("Unverified kernel interface " + id);
      if (
        !Number.isSafeInteger(row.TX) ||
        row.TX < 0 ||
        !Number.isSafeInteger(row.RX) ||
        row.RX < 0 ||
        (prior && (row.RX < prior.rx || row.TX < prior.tx))
      )
        throw Error("Invalid kernel counters " + id);
      if (
        row.Handshake !== true ||
        !Number.isSafeInteger(row.HandshakeTime) ||
        row.HandshakeTime <= 0
      )
        throw Error("Missing kernel handshake " + id);
      if (prior && row.HandshakeTime !== prior.handshake)
        throw Error("Kernel handshake changed " + id);
      indexes.set(id, row.Index);
      previous.set(id, {
        rx: row.RX,
        tx: row.TX,
        handshake: row.HandshakeTime,
      });
      return {
        id,
        handshake: row.HandshakeTime as number,
        index: row.Index,
        rx: row.RX as number,
        tx: row.TX as number,
      };
    });
  }
  record("WireGuard user baseline", { peers: checkPeers(await evidence()) });
  for (const phase of ["stats", "denied", "swapped"] as const) {
    if (phase !== "stats") {
      const action = phase === "denied" ? "users-revoke " : "users-grant ";
      if ((await invoke(action + users.user)) !== "")
        throw Error("Unexpected grant change reply");
    }
    const swapped = phase === "swapped";
    for (const owner of [true, false]) {
      const user = owner ? 0 : users.user;
      const uid = owner ? users.ownerUid : users.otherUid;
      const index = owner !== swapped ? 0 : 1;
      const allowed = phase === "denied" ? null : ids[index];
      const denied = phase === "denied" ? "both" : ids[1 - index];
      const step =
        phase === "denied" ? "WireGuard user denied" : "WireGuard user traffic";
      // Each stats query independently validates the active routing policy.
      const before = await counters(phase);
      const output = await command(
        [
          "shell",
          "am instrument --user " +
            user +
            " -w -r -e scenario " +
            (denied === "both" ? "denied-all" : probeScenario(denied, true)) +
            " org.jesusos.wgprobe/.Probe",
        ],
        35000,
      );
      const values = probeResult(output, String(uid), denied, true, (fields) =>
        record(step + " failed", {
          swapped,
          user,
          uid,
          allowed,
          denied,
          values: fields,
        }),
      );
      if (allowed) observed[allowed]++;
      const after = await counters(phase);
      if (
        allowed &&
        (after[index].rx <= before[index].rx ||
          after[index].tx <= before[index].tx)
      )
        throw Error("No authenticated progress on " + allowed);
      const peers = checkPeers(await evidence());
      record(step, {
        swapped,
        user,
        uid,
        allowed,
        denied,
        values,
        before,
        after,
        peers,
      });
    }
  }
}
