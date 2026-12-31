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
