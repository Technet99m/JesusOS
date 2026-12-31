import { expect, test } from "bun:test"
import { contact, ContactWriter, direction, TouchSequence } from "./gestures"

function pair(x: number, y: number) {
  return [0, 1].map((identifier) => ({ identifier, clientX: x + identifier * 32, clientY: y }))
}

test("mouse gesture thresholds follow the scaled phone coordinates", () => {
  const [from] = pair(0, 0)
  expect(direction(from, pair(23, 0)[0], 0.5)).toBeUndefined()
  expect(direction(from, pair(24, 12)[0], 0.5)).toBe("right")
  expect(direction(from, pair(-60, -60)[0], 1)).toBeUndefined()
})

test("long swipes advance once on first lift, then require a fresh sequence", () => {
  const swipe = new TouchSequence()
  for (const [dx, dy, action] of [
    [1, 0, "right"],
    [-1, 0, "left"],
    [0, 1, "down"],
    [0, -1, "up"],
  ] as const) {
    for (const distance of [0, 50, 120, 370]) {
      expect(swipe.update(pair(dx * distance, dy * distance), 1)).toBeUndefined()
    }
    expect(swipe.update(pair(0, 0).slice(0, 1), 1)).toBe(action)
    expect(swipe.update(pair(10, 0), 1)).toBeUndefined()
    expect(swipe.update(pair(190, 0), 1)).toBeUndefined()
    expect(swipe.update([], 1)).toBeUndefined()
  }
})

test("reject pinches, three fingers, cancellation, and ordinary app scrolling", () => {
  const swipe = new TouchSequence()
  const start = pair(0, 0)
  swipe.update(start, 1)
  swipe.update([pair(0, 120)[0], pair(0, -120)[1]], 1)
  expect(swipe.update([], 1)).toBeUndefined()
  for (const cancel of [() => swipe.cancel(), () => swipe.update([...start, start[0]], 1)]) {
    swipe.update(start, 1)
    swipe.update(pair(0, -160), 1)
    cancel()
    expect(swipe.update([], 1)).toBeUndefined()
  }
  swipe.update([start[0]], 1)
  swipe.update([pair(0, 160)[0]], 1)
  expect(swipe.update([], 1)).toBeUndefined()
})

test("single contact coordinates follow a scaled and letterboxed screen", () => {
  const rect = { left: 15, top: 2, width: 360, height: 840 }
  expect(contact("d", { clientX: 195, clientY: 422 }, rect)).toBe("d80008000")
  expect(contact("m", { clientX: -1, clientY: 920 }, rect)).toBe("m0000ffff")
})

test("the viewer forwards one complete contact and cancels on disconnect", () => {
  const packets: number[][] = []
  const writer = new ContactWriter((packet) => packets.push([...packet]))
  const a = {},
    b = {}
  for (const data of ["", "d0000000", "d0000ffff!", "dnotvalid", "m00000000", "u00000000"])
    writer.receive(a, data)
  writer.receive(a, "d0000ffff")
  writer.receive(b, "d00000000")
  writer.receive(b, "m00000000")
  writer.receive(b, "u00000000")
  writer.release(b)
  writer.receive(a, "m12345678")
  writer.release(a)
  writer.receive(a, "u00000000")
  writer.receive(b, "d80004000")
  writer.receive(b, "u80004000")
  writer.release(b)
  expect(packets).toEqual([
    ["d".charCodeAt(0), 0, 0, 255, 255],
    ["m".charCodeAt(0), 18, 52, 86, 120],
    ["c".charCodeAt(0), 0, 0, 0, 0],
    ["d".charCodeAt(0), 128, 0, 64, 0],
    ["u".charCodeAt(0), 128, 0, 64, 0],
  ])
})
