import { expect, test } from "bun:test"
import { direction, TouchSequence } from "./gestures"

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
