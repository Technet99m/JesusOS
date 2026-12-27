import { requireRuntime } from "./runtime-identity";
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
  await withDebugSettings(dir, boot, command, record, async () => {
    if (
      /disabled|cannot|denied|not allowed|refused/i.test(
        await command(["root"]),
      )
    )
      throw Error("Guest debug bridge is disabled");
    await waitShell(0);
    try {
      const before = await requireRuntime(shell, record);
      await checkLineageShell(command, boot, 0);
      await shell("setprop ctl.restart jesus-runtime");
      await requireRuntime(shell, record, before);
    } finally {
      await checkLineageShell(command, boot, 0);
      await command(["unroot"]);
      await waitShell(2000);
    }
  });
}
