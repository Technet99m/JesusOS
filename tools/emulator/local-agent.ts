import { withDebugSettings } from "./debug-settings";
import { setupPhoneGuest } from "./phone-guest";
import { AdbFailure } from "./host";
import { existsSync } from "node:fs";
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
export async function testLocalAgent(
  dir: string,
  boot: string,
  command: Command,
  record: RecordStep,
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
  await withDebugSettings(dir, boot, command, record, async () => {
    const phone = await setupPhoneGuest(dir, boot, command);
    try {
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
        const files = ["enter", "base.tar", "bin.tar", "guest-check", "probe"];
        for (const file of ["t3check", "offline", "phone-mcp"])
          if (existsSync(join(dir, file))) files.push(file);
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
          "mkdir -m 755 root && tar -xf base.tar -C root && mkdir -p root/usr/local && tar -xf bin.tar -C root/usr/local",
          120000,
        );
        for (const name of files.slice(3))
          await stage(
            "cp " +
              name +
              " root/usr/local/bin/" +
              name +
              " && chmod 755 root/usr/local/bin/" +
              name,
          );
        await stage(
          "echo " +
            phone.uid +
            " >root/etc/jesusos-phone-uid && chmod 644 root/etc/jesusos-phone-uid && chmod 700 enter",
        );
        record("Guest runtime extracted", {});
        const result = await shell(
          "cd " + guest + " && ./enter 2>&1; echo EXIT=$?",
          320000,
        );
        for (const line of result.split(/\r?\n/)) {
          if (
            /^(identity |auth=|stage=|result=|bootstrap:|t3 |EXIT=|PASS |FAIL |RESULT )[a-zA-Z0-9._ :=+,/()%-]{1,240}$/.test(
              line,
            ) ||
            /^\{"stage":"[a-z0-9_]+","ok":(?:true|false)[a-z0-9_",:{}-]{1,180}$/.test(
              line,
            )
          )
            record("Local agent", { line });
        }
        if (
          !result.endsWith("EXIT=0") ||
          !result.includes("identity uid=5901 ")
        )
          throw Error("In-guest agent verification failed");
      } finally {
        await checkLineageShell(command, boot, 0);
        await command(["unroot"]);
        await waitBridge(2000);
        record("Guest shell restored", {});
      }
    } finally {
      await phone.restore();
    }
  });
}
