import { constants, openSync, writeSync } from "node:fs"
import { createConnection, type Socket } from "node:net"
import { dirname, join } from "node:path"
import { ContactWriter } from "./gestures"

const socket = process.argv[2]
// Only the private guest plugin opens the read end. No new network port.
let touch: ContactWriter | undefined
try {
  const fd = openSync(
    join(dirname(socket), "touch"),
    constants.O_WRONLY | constants.O_NONBLOCK | constants.O_NOFOLLOW,
  )
  touch = new ContactWriter((packet) => writeSync(fd, packet))
} catch {
  console.warn("Simulator touchscreen unavailable. Using VNC pointer drags.")
}
const bundle = await Bun.build({
  entrypoints: [import.meta.dir + "/client.js"],
  target: "browser",
  define: { SIM_TOUCH: String(!!touch) },
})
if (!bundle.success) throw new AggregateError(bundle.logs)
const client = await bundle.outputs[0].text()
const port = Number(process.env.SIM_PORT ?? 4876)
Bun.serve({
  hostname: "127.0.0.1",
  port,
  fetch(req, server) {
    const host = req.headers.get("host")
    if (host !== "127.0.0.1:" + port && host !== "localhost:" + port)
      return new Response(null, { status: 403 })
    switch (new URL(req.url).pathname) {
      case "/":
        return new Response(Bun.file(import.meta.dir + "/index.html"), {
          headers: { "X-Frame-Options": "DENY" },
        })
      case "/client.js":
        return new Response(client, { headers: { "Content-Type": "text/javascript" } })
      case "/display":
        if (req.headers.get("origin") === "http://" + host && server.upgrade(req, { data: {} }))
          return
    }
    return new Response(null, { status: 404 })
  },
  websocket: {
    data: {} as { peer?: Socket },
    idleTimeout: 0,
    open(ws) {
      const peer = (ws.data.peer = createConnection(socket))
      peer.on("data", (bytes) => {
        const sent = ws.sendBinary(bytes)
        if (sent < 0) peer.pause()
        if (sent === 0) ws.close()
      })
      peer.on("error", () => ws.close())
      peer.on("close", () => ws.close())
    },
    drain(ws) {
      ws.data.peer?.resume()
    },
    message(ws, data) {
      // noVNC sends only binary frames. Text is reserved for a single contact.
      if (typeof data === "string") touch?.receive(ws.data, data)
      else ws.data.peer?.write(data)
    },
    close(ws) {
      touch?.release(ws.data)
      ws.data.peer?.destroy()
    },
  },
})
console.log("http://127.0.0.1:" + port)
