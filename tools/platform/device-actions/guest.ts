// Runs inside the private user and network namespace made by the test. It relays the
// endpoint's abstract socket to the Java process. phone-mcp talks to the test directly.
import { join } from "node:path";

const [dir, uid] = Bun.argv.slice(2);
type Peer = Bun.Socket<{ other?: Peer; early: Buffer[] }>;
const relay: Bun.SocketHandler<Peer["data"]> = {
  data(from, bytes) {
    // phone-mcp can write before the connection to Java is open.
    if (from.data.other) from.data.other.write(bytes);
    else from.data.early.push(Buffer.from(bytes));
  },
  close: (from) => void from.data.other?.end(),
  error: (from) => void from.data.other?.end(),
};
Bun.listen<Peer["data"]>({
  unix: "\0org.jesusos.actions.v1",
  socket: {
    ...relay,
    async open(client) {
      client.data = { early: [] };
      const java: Peer = await Bun.connect<Peer["data"]>({
        unix: join(dir, "org.jesusos.actions.v1"),
        data: { other: client, early: [] },
        socket: relay,
      });
      client.data.other = java;
      for (const bytes of client.data.early) java.write(bytes);
    },
  },
});
const mcp = Bun.spawn(
  [join(dir, "phone-mcp"), "--controller-uid", uid, "--actions"],
  { stdin: "inherit", stdout: "inherit", stderr: "inherit" },
);
process.exit(await mcp.exited);
