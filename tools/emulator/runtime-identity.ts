import { checkCancelled } from "./host";
import type { RecordStep } from "./live-t3";

type Shell = (line: string) => Promise<string>;
type Runtime = { daemon: string; server: string };

export async function requireRuntime(
  shell: Shell,
  record: RecordStep,
  previous?: Runtime,
): Promise<Runtime> {
  const until = performance.now() + (previous ? 30000 : 4000);
  let prior: Runtime | undefined;
  do {
    checkCancelled();
    const running =
      (await shell("getprop init.svc.jesus-runtime")) === "running";
    const rows = (await shell("ps -A -o LABEL,UID,PID,PPID,NAME"))
      .split(/\r?\n/)
      .flatMap((line) => {
        const m = line.match(
          /^u:r:jesus_runtime:s0\s+5901\s+(\d+)\s+(\d+)\s+(jesusd|t3)$/,
        );
        return m ? [{ pid: m[1], parent: m[2], name: m[3] }] : [];
      });
    const daemons = rows.filter((p) => p.name === "jesusd" && p.parent === "1");
    const servers = rows.filter(
      (p) => p.name === "t3" && p.parent === daemons[0]?.pid,
    );
    if (running && daemons.length === 1 && servers.length === 1) {
      const daemon = daemons[0].pid,
        server = servers[0].pid;
      if (
        daemon === prior?.daemon &&
        server === prior.server &&
        (!previous ||
          (daemon !== previous.daemon && server !== previous.server))
      ) {
        record("Managed T3 server", {
          uid: 5901,
          domain: "jesus_runtime",
          daemon: Number(daemon),
          server: Number(server),
          restarted: !!previous,
        });
        return { daemon, server };
      }
      prior = { daemon, server };
    } else prior = undefined;
    await Bun.sleep(200);
  } while (performance.now() < until);
  throw Error("No stable managed T3 server");
}
