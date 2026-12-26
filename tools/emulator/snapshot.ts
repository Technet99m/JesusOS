import { AdbFailure } from "./host";

// Run only on the same owned AVD immediately after saving the clean snapshot.
// The marker is created after the save, so no marker or secret enters the snapshot.
export async function restoreSnapshot(
  command: (args: string[], ms?: number) => Promise<string>,
  ports: number[],
  boot: string,
  systemServer: string,
  timeoutMs: number,
) {
  const name = "jesusos-snapshot-" + crypto.randomUUID();
  const create =
    "cd /data/local/tmp && set -C && printf changed > " +
    name +
    " && sync && cat " +
    name;
  if ((await command(["shell", create])) !== "changed")
    throw Error("Snapshot marker was not written");
  const started = performance.now();
  const reply = await command(
    ["emu", "avd", "snapshot", "load", "clean"],
    90000,
  );
  if (/^KO/m.test(reply)) throw Error("Snapshot load rejected");
  // Loading memory and userdata interrupts the bridge. Only retry the
  // read-only checks. A second load could hide a failed first attempt.
  const deadline = performance.now() + timeoutMs;
  const budget = () =>
    Math.max(1, Math.min(5000, deadline - performance.now()));
  const markerCheck =
    "if test -e " + name + "; then echo present; else echo absent; fi";
  const directory = "cd /data/local/tmp && test -r . && test -x . && ";
  const read =
    directory +
    "cat /proc/sys/kernel/random/boot_id && pidof system_server && " +
    "getprop sys.boot_completed && getenforce && " +
    markerCheck;
  while (performance.now() < deadline) {
    let state: string;
    try {
      await command(["connect", "emu:" + ports.join(",")], budget());
      state = await command(["shell", read], budget());
    } catch (error) {
      if (!(error instanceof AdbFailure)) throw error;
      await Bun.sleep(
        Math.min(500, Math.max(0, Math.ceil(deadline - performance.now()))),
      );
      continue;
    }
    if (performance.now() > deadline) break;
    const [id, pid, ready, security, marker, extra] = state.split(/\s+/);
    if (
      id !== boot ||
      pid !== systemServer ||
      ready !== "1" ||
      security !== "Enforcing" ||
      extra !== undefined
    )
      throw Error("Snapshot guest state changed");
    if (marker !== "absent") throw Error("Snapshot did not rewind userdata");
    return {
      async afterReboot() {
        if ((await command(["shell", directory + markerCheck])) !== "absent")
          throw Error("Snapshot marker returned after reboot");
      },
      name: "clean",
      id,
      pid,
      marker,
      durationMs: Math.round(performance.now() - started),
    };
  }
  throw Error("Snapshot reconnect timeout");
}
