import { withDebugSettings } from "./debug-settings";
import { AdbFailure, checkCancelled } from "./host";
import { checkLineageShell } from "./identity";
import type { RecordStep } from "./live-t3";

// Optional fault injection, strictly after the unprivileged fresh + reboot proof.
export async function restartRuntime(
  dir: string,
  boot: string,
  command: (args: string[], ms?: number) => Promise<string>,
  record: RecordStep,
) {
  const shell = (line: string) => command(["shell", line], 5000);
  async function waitShell(uid: 0 | 2000) {
    const deadline = performance.now() + 30000;
    while (performance.now() < deadline) {
      checkCancelled();
      try {
        if ((await shell("id -u")) === String(uid))
          return await checkLineageShell(command, boot, uid);
      } catch (error) {
        if (!(error instanceof AdbFailure)) throw error;
      }
      await Bun.sleep(500);
    }
    throw Error("Debug bridge did not return");
  }
  async function pid() {
    const lines = (await shell("ps -A -o LABEL,UID,PID,NAME")).split(/\r?\n/);
    const matches = lines.flatMap((line) => {
      const row = line.match(
        /^u:r:jesus_runtime:s0\s+5901\s+([1-9]\d*)\s+jesusd$/,
      );
      return row ? [row[1]] : [];
    });
    if (matches.length > 1) throw Error("Duplicate runtime processes");
    return matches[0];
  }
  await withDebugSettings(dir, boot, command, record, async () => {
    if (
      /disabled|cannot|denied|not allowed|refused/i.test(
        await command(["root"]),
      )
    )
      throw Error("Guest debug bridge is disabled");
    await waitShell(0);
    try {
      const before = await pid();
      if (!before) throw Error("Missing managed runtime");
      await checkLineageShell(command, boot, 0);
      await shell("setprop ctl.restart jesus-runtime");
      const end = performance.now() + 30000;
      while (performance.now() < end) {
        checkCancelled();
        const after = await pid();
        if (after && after !== before) {
          record("Runtime restarted", { uid: 5901, changed: true });
          return;
        }
        await Bun.sleep(500);
      }
      throw Error("Runtime did not restart");
    } finally {
      await checkLineageShell(command, boot, 0);
      await command(["unroot"]);
      await waitShell(2000);
    }
  });
}
