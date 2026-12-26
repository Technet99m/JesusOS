import { expect, test } from "bun:test";
import { AdbFailure } from "./host";
import { restoreSnapshot } from "./snapshot";

const id = "12345678-abcd-1234-abcd-123456789abc";
const state = id + "\n479\n1\nEnforcing\nabsent";
const ports = [5580, 5581];

function guest(
  reply = state,
  ack = "OK",
  marker = "changed",
  offline: boolean | Error | "always" = false,
) {
  let path = "",
    loads = 0,
    connections = 0;
  return {
    run: (timeout = 2000) =>
      restoreSnapshot(
        async (args) => {
          if (args[0] === "emu") {
            expect(args).toEqual(["emu", "avd", "snapshot", "load", "clean"]);
            expect(path).toMatch(/^jesusos-snapshot-[a-f0-9-]{36}$/);
            loads++;
            return ack;
          }
          if (args[0] === "connect") {
            expect(args[1]).toBe("emu:5580,5581");
            connections++;
            if (offline && (connections === 1 || offline === "always"))
              throw offline instanceof Error
                ? offline
                : new AdbFailure("offline");
            return "";
          }
          expect(args[0]).toBe("shell");
          if (args[1].includes("printf changed")) {
            path = args[1].split(" > ")[1].split(" ")[0];
            expect(args[1].endsWith("sync && cat " + path)).toBeTrue();
            return marker;
          }
          expect(args[1]).toContain("test -e " + path + ";");
          return reply;
        },
        ports,
        id,
        "479",
        timeout,
      ),
    counts: () => [loads, connections],
  };
}

test("restore once and reconnect only to the owned emulator", async () => {
  const g = guest(state, "OK", "changed", true);
  expect(await g.run()).toMatchObject({
    id,
    pid: "479",
    marker: "absent",
    name: "clean",
  });
  expect(g.counts()).toEqual([1, 2]);
});
test("reject false restores and require the original enforcing guest", async () => {
  for (const bad of [
    state.replace("absent", "present"),
    state.replace(id, crypto.randomUUID()),
    state.replace("479", "444"),
    state.replace("Enforcing", "Permissive"),
    state.replace("\n1\n", "\n0\n"),
    state + " extra",
    "",
  ]) {
    const g = guest(bad);
    await expect(g.run()).rejects.toThrow("Snapshot");
    expect(g.counts()).toEqual([1, 1]);
  }
});
test("load errors are fatal and retries are bounded", async () => {
  const g = guest(state, "OK", "missing");
  await expect(g.run()).rejects.toThrow("marker");
  expect(g.counts()).toEqual([0, 0]);
  const rejected = guest(state, "KO: invalid");
  await expect(rejected.run()).rejects.toThrow("load rejected");
  expect(rejected.counts()).toEqual([1, 0]);
  const lost = guest(state, "OK", "changed", "always");
  await expect(lost.run(10)).rejects.toThrow("timeout");
  expect(lost.counts()[0]).toBe(1);
});

test("propagate cancellation and listener ownership errors without a retry", async () => {
  for (const message of [
    "Cancelled",
    "emulator exited",
    "Unowned listener",
    "Non-loopback listener",
  ]) {
    const g = guest(state, "OK", "changed", Error(message));
    await expect(g.run()).rejects.toThrow(message);
    expect(g.counts()).toEqual([1, 1]);
  }
});
