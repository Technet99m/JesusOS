import { service, type Env } from "./host";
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

// Only used after two identity checks on an owned, freshly wiped userdebug guest.
// The unprivileged probe APK never receives the helper, test keys or shell access.
export async function testWireGuard(
  dir: string,
  home: string,
  command: Command,
  record: RecordStep,
  env: Env,
) {
  const path = join(home, "wireguard");
  const guest = "/data/local/tmp/jesus-wg-test";
  const shell = (line: string) => command(["shell", line]);
  const status = () =>
    JSON.parse(readFileSync(join(path, "status.json"), "utf8"));
  async function waitFor(state: string) {
    for (let i = 0; i < 50; i++) {
      if (!peer.running()) throw Error("WireGuard fixture exited");
      if (
        existsSync(join(path, "status.json")) &&
        status().running &&
        status().a.state === state
      )
        return;
      await Bun.sleep(200);
    }
    throw Error("WireGuard peer did not reach " + state);
  }
  async function change(action: string, state: string) {
    writeFileSync(join(path, "pending"), action);
    renameSync(join(path, "pending"), join(path, "control"));
    await waitFor(state);
  }
  if ((await shell("getprop ro.build.type")) !== "userdebug")
    throw Error("Requires userdebug");
  const installed = await command(
    ["install", "-t", join(dir, "ProbeApp.apk")],
    60000,
  );
  if (!/^Success$/m.test(installed))
    throw Error("WireGuard probe installation failed");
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
  let created = false,
    initialized = false,
    removed: "a" | "b" | undefined,
    root = false,
    success = false;
  let input: Buffer | undefined;
  const invoke = (op: string) =>
    command(["shell", "-T", "cd " + guest + " && ./probe " + op], 15000, input);
  async function bridge(uid: string) {
    for (let i = 0; i < 30; i++) {
      await Bun.sleep(500);
      try {
        if ((await command(["shell", "id -u"], 2000)) === uid) return;
      } catch {
        /* guest adbd restarts */
      }
    }
    throw Error("Debug bridge did not reach expected UID");
  }
  try {
    await waitFor("up");
    root = true;
    const reply = await command(["root"]);
    if (/disabled|cannot|denied|not allowed|refused/i.test(reply))
      throw Error("Guest does not allow the userdebug root bridge");
    await bridge("0");
    if ((await shell("getenforce")) !== "Enforcing")
      throw Error("Expected enforcing guest");
    await shell("mkdir -m 700 " + guest);
    created = true;
    await command(["push", join(dir, "probe"), guest + "/probe"]);
    await shell("chmod 700 " + guest + "/probe");
    input = Buffer.concat([
      readFileSync(join(path, "client-a.conf")),
      Buffer.from([0]),
      readFileSync(join(path, "client-b.conf")),
    ]);
    const init = await invoke("init");
    initialized = true;
    const uid = init.match(/^ready uid=(1\d{4})$/)?.[1];
    if (!uid) throw Error("Missing application UID");

    record("WireGuard interfaces", { uid, mode: "kernel userdebug fixture" });
    let previous: ReturnType<typeof status> | undefined;
    async function phase(
      name: string,
      offline?: "a" | "b",
      restarted?: "a" | "b",
    ) {
      const output = await command(
        [
          "shell",
          "am instrument -w -r -e scenario " +
            (offline ? "down-" + offline : "normal") +
            " org.jesusos.wgprobe/.Probe",
        ],
        35000,
      );
      const values = probeResult(
        output,
        uid!,
        offline === "a",
        !!removed,
        (values) => record("WireGuard " + name + " failed", { values }),
        offline === "b",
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
      for (const id of ["a", "b"]) {
        const p = current[id],
          old = previous?.[id];
        if (!p.last_handshake_unix) throw Error("Missing peer handshake");
        for (const field of [
          "requests_v4",
          "requests_v6",
          "dns_v4",
          "dns_v6",
        ]) {
          const delta = p[field] - (old?.[field] ?? 0);
          if (offline === id ? delta !== 0 : !(delta > 0))
            throw Error("Wrong peer traffic in " + name);
        }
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
    await change("drop-a", "dropped");
    const during = await phase("peer A offline", "a");
    if (
      during[0].RX !== before[0].RX ||
      during[1].RX <= before[1].RX ||
      during[1].TX <= before[1].TX
    )
      throw Error("No progress on B");
    await invoke("stop-a");
    removed = "a";
    const [remaining] = await phase("A removed", "a");
    if (remaining.RX <= during[1].RX || remaining.Index !== before[1].Index)
      throw Error("B stalled while A stopped");
    await change("up-a", "up");
    await invoke("start-a");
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
    await invoke("stop-b");
    removed = "b";
    const [split] = await phase("B removed", "b");
    if (
      split.Index !== after[0].Index ||
      split.RX <= after[0].RX ||
      split.TX <= after[0].TX
    )
      throw Error("A stalled while B stopped");
    await invoke("start-b");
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
    if (initialized)
      await invoke("cleanup").catch(() => errors.push("interfaces"));
    input?.fill(0);
    if (created)
      await shell(
        "cd " + guest + " && rm probe && cd .. && rmdir jesus-wg-test",
      ).catch(() => errors.push("helper"));
    if (root)
      // The bridge can drop its connection before acknowledging the restart.
      await command(["unroot"]).catch(() => undefined);
    if (root) await bridge("2000").catch(() => errors.push("unroot"));
    await peer.stop().catch(() => errors.push("peers"));
    for (const file of ["client-a.conf", "client-b.conf"]) {
      const key = join(path, file);
      if (existsSync(key)) unlinkSync(key);
    }
    record("WireGuard cleanup", { errors });
    if (success && errors.length) throw Error("WireGuard teardown incomplete");
  }
  await profileTests(dir, command, record);
}

async function profileTests(dir: string, command: Command, record: RecordStep) {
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

// Only publish the fixed schema. Neither failed instrumentation nor a malformed
// result can add arbitrary text to the evidence or hide an earlier failure.
export function probeResult(
  output: string,
  uid: string,
  down: boolean,
  removed: boolean,
  failure?: (values: Record<string, string>) => void,
  downB = false,
) {
  const lines = output.split(/\r?\n/);
  const values: Record<string, string> = {};
  for (const [_, key, value] of output.matchAll(
    /^INSTRUMENTATION_RESULT: (a4|a6|b4|b6|dns_a4|dns_a6|dns_b4|dns_b6|dns_a_timeout|dns_a_no_route|dns_b_timeout|dns_b_no_route|uid|result|a_timeout|a_no_route|b_timeout|b_no_route)=(OK|DOWN|ERROR|PASS|FAIL|\d+)\r?$/gm,
  )) {
    if (key in values) throw Error("Duplicate probe result");
    values[key] = value;
  }
  const expected = down ? "DOWN" : "OK";
  const expectedB = downB ? "DOWN" : "OK";
  const removedA = removed && down;
  if (
    lines.at(-1) !== "INSTRUMENTATION_CODE: -1" ||
    lines.some((line) => line.startsWith("INSTRUMENTATION_FAILED")) ||
    values.uid !== uid ||
    // Normal runs can retry two rounds while a peer completes its handshake.
    (downB && (!removed || down)) ||
    (down || downB
      ? values.b_timeout !== "0"
      : !/^[0-4]$/.test(values.b_timeout)) ||
    values.b_no_route !== (downB ? "6" : "0") ||
    values.dns_b_no_route !== (downB ? "2" : "0") ||
    values.dns_b_timeout !== "0" ||
    (down || downB
      ? values.a_timeout !== (removed ? "0" : "6")
      : !/^[0-4]$/.test(values.a_timeout)) ||
    values.dns_a_timeout !== (down && !removed ? "2" : "0") ||
    values.dns_a_no_route !== (removedA ? "2" : "0") ||
    values.a_no_route !== (removedA ? "6" : "0") ||
    values.result !== "PASS" ||
    values.dns_a4 !== expected ||
    values.dns_a6 !== expected ||
    values.dns_b4 !== expectedB ||
    values.dns_b6 !== expectedB ||
    values.a4 !== expected ||
    values.a6 !== expected ||
    values.b4 !== expectedB ||
    values.b6 !== expectedB
  ) {
    failure?.(values);
    throw Error("Unexpected probe result");
  }

  return values;
}
