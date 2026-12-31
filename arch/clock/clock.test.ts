import { afterEach, expect, test } from "bun:test"

// QML loads this file as a plain script, so it has no exports.
const source = await Bun.file(import.meta.dir + "/../package/ClockTime.js").text()
const names = [...source.matchAll(/^function (\w+)/gm)].map((match) => match[1])
const time = new Function(source + "\nreturn {" + names + "}")()

const zone = process.env.TZ
afterEach(() => {
  process.env.TZ = zone ?? "UTC"
})
const alarm = (hour: number, minute: number, days: number[] = [], more = {}) => ({
  id: 1,
  hour,
  minute,
  days,
  label: "",
  enabled: true,
  ...more,
})
const next = (a: object, after: string) =>
  new Date(time.nextAlarm(a, Date.parse(after))).toISOString()

test("an alarm rings at its next local minute", () => {
  process.env.TZ = "Europe/Kyiv"
  expect(next(alarm(7, 0), "2026-12-31T04:59:59Z")).toBe("2026-12-31T05:00:00.000Z")
  expect(next(alarm(7, 0), "2026-12-31T05:00:00Z")).toBe("2027-01-01T05:00:00.000Z")
  // Thursday evening, Mondays only.
  expect(next(alarm(7, 0, [1]), "2026-12-31T20:00:00Z")).toBe("2027-01-04T05:00:00.000Z")
  // The same weekday, already past, waits a week.
  expect(next(alarm(7, 0, [4]), "2026-12-31T20:00:00Z")).toBe("2027-01-07T05:00:00.000Z")
})

test("daylight saving neither skips nor repeats an alarm", () => {
  process.env.TZ = "Europe/Kyiv"
  // 03:30 does not exist on 28 March 2027.
  expect(next(alarm(3, 30), "2027-03-27T20:00:00Z")).toBe("2027-03-28T01:30:00.000Z")
  // 03:30 happens twice on 31 October 2027. It rings once.
  const first = time.nextAlarm(alarm(3, 30), Date.parse("2027-10-30T20:00:00Z"))
  expect(new Date(first).toISOString()).toBe("2027-10-31T00:30:00.000Z")
  expect(new Date(time.nextAlarm(alarm(3, 30), first)).toISOString()).toBe(
    "2027-11-01T01:30:00.000Z",
  )
})

test("only an enabled alarm inside the checked interval is due", () => {
  process.env.TZ = "UTC"
  const at = Date.parse("2026-12-31T07:00:00Z")
  const due = (from: number, to: number, a = alarm(7, 0)) => time.dueAlarms([a], from, to)
  expect(due(at - 10, at)).toMatchObject([{ at, late: false }])
  expect(due(at, at + 30000)).toEqual([])
  expect(due(at - 60000, at - 1)).toEqual([])
  expect(due(at + 60000, at - 60000)).toEqual([])
  expect(due(at - 10, at, alarm(7, 0, [], { enabled: false }))).toEqual([])
  expect(due(at - 10, at + 3600000)).toMatchObject([{ late: true }])
})

test("a damaged file yields only its valid alarms", () => {
  for (const text of ["", "{", "null", "[]", '{"alarms":3}'])
    expect(time.readAlarms(text)).toEqual([])
  const good = alarm(6, 5, [1, 2], { label: "Run" })
  const text = JSON.stringify({
    alarms: [null, alarm(24, 0), alarm(1, 60), alarm(1, 1, [7]), good],
  })
  expect(time.readAlarms(text)).toEqual([good])
})

test("durations and labels", () => {
  expect(time.duration(3599999)).toBe("59:59")
  expect(time.duration(3600000)).toBe("1:00:00")
  expect(time.countdown(59001)).toBe("01:00")
  expect(time.countdown(0)).toBe("00:00")
  expect(time.hundredths(61239)).toBe(".23")
  expect(time.keypad("130")).toBe(90000)
  expect(time.keypad("")).toBe(0)
  expect(time.keypad("10000")).toBe(3600000)
  expect(time.clock(0, 5, true)).toBe("00:05")
  expect(time.clock(0, 5, false)).toBe("12:05 am")
  expect(time.clock(12, 0, false)).toBe("12:00 pm")
  expect(time.until(1)).toBe("in 1 min")
  expect(time.until(90060000)).toBe("in 1 d 1 h 1 min")
  expect(time.dayNames([])).toBe("Once")
  expect(time.dayNames([5, 4, 3, 2, 1])).toBe("Weekdays")
  expect(time.dayNames([0, 6])).toBe("Weekends")
  expect(time.dayNames([0, 1])).toBe("Mon Sun")
})
