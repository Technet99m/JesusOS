export type Point = { clientX: number; clientY: number }
type Contact = Point & { identifier: number }

// Match the s6sy761 forwarder at 3 physical pixels per logical pixel.
export function direction(from: Point, to: Point, scale: number) {
  const dx = (to.clientX - from.clientX) / scale
  const dy = (to.clientY - from.clientY) / scale
  if (Math.abs(dx) >= Math.max(48, 2 * Math.abs(dy))) return dx < 0 ? "left" : "right"
  if (Math.abs(dy) >= Math.max(48, 2 * Math.abs(dx))) return dy < 0 ? "up" : "down"
}

// Commit at the first lift. Ignore any remaining contacts until all lift.
export class TouchSequence {
  private start?: Contact[]
  private latest: Contact[] = []
  private done = false

  update(touches: Contact[], scale: number) {
    if (!touches.length && !this.start) this.done = false
    if (this.done) return
    if (touches.length > 2) {
      this.cancel()
    } else if (touches.length === 2) {
      this.start ??= touches
      this.latest = touches
    } else if (this.start) {
      const [a, b] = this.start.map((t) => {
        const end = this.latest.find((p) => p.identifier === t.identifier)
        return end && direction(t, end, scale)
      })
      this.cancel(touches.length > 0)
      if (a === b) return a
    }
  }

  cancel(remaining = true) {
    this.start = undefined
    this.done = remaining
  }
}

// The simulator's single contact uses output fractions, independent of the
// phone resolution and the scale or letterboxing of the viewer.
export function contact(
  action: "d" | "m" | "u" | "c",
  point: Point,
  rect: Pick<DOMRect, "left" | "top" | "width" | "height">,
) {
  function fraction(value: number) {
    return Math.round(Math.max(0, Math.min(value, 1)) * 65535)
      .toString(16)
      .padStart(4, "0")
  }
  return (
    action +
    fraction((point.clientX - rect.left) / rect.width) +
    fraction((point.clientY - rect.top) / rect.height)
  )
}

// Keep different viewers from finishing or moving each other's contact.
export class ContactWriter {
  private owner?: object

  constructor(private write: (packet: Uint8Array) => void) {}

  receive(peer: object, data: string) {
    if (data.length !== 9 || !/^[dmuc][0-9a-f]{8}$/.test(data)) return
    const action = data[0]
    if (action === "d" ? !!this.owner : this.owner !== peer) return
    const packet = new Uint8Array(5)
    packet[0] = data.charCodeAt(0)
    packet.set(Uint8Array.fromHex(data.slice(1)), 1)
    this.write(packet)
    this.owner = action === "u" || action === "c" ? undefined : peer
  }

  release(peer: object) {
    if (this.owner === peer) this.receive(peer, "c00000000")
  }
}
