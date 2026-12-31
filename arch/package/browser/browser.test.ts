import { afterAll, expect, test } from "bun:test"
import {
  chmodSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  statSync,
  writeFileSync,
} from "node:fs"
import { tmpdir } from "node:os"
import { join } from "node:path"
import { runInNewContext } from "node:vm"

const root = mkdtempSync(join(tmpdir(), "jesus-browser-"))
const ardia = join(root, "ardia")
mkdirSync(join(ardia, "bin"), { recursive: true })
mkdirSync(join(ardia, "lib/ardia"), { recursive: true })
const manifest = join(ardia, "lib/ardia/manifest.json")
writeFileSync(manifest, '{"chromium_version":"159.0.8154.112"}')
writeFileSync(join(ardia, "bin/ardia"), '#!/bin/sh\nprintf "%s\\n" "$@"\n')
chmodSync(join(ardia, "bin/ardia"), 0o755)

const launcher = join(import.meta.dir, "jesus-browser")
const data = join(root, "data/jesus-browser")
function launch(...args: string[]) {
  const env = {
    ...process.env,
    JESUSOS_ARDIA: ardia,
    JESUSOS_OSK: join(root, "keyboard"),
    XDG_DATA_HOME: join(root, "data"),
  }
  const run = Bun.spawnSync([launcher, ...args], { env })
  return { code: run.exitCode, args: run.stdout.toString().trimEnd().split("\n") }
}

test("starts Ardia as a phone and leaves its protections alone", () => {
  const { code, args } = launch("https://example.org/?a=1&b=2")
  expect(code).toBe(0)
  expect(args).toContain(
    "--user-agent=Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Mobile Safari/537.36",
  )
  expect(args).toContain(`--load-extension=${data}/identity`)
  // Ardia drops --open-url when it is already running, so the link goes bare.
  expect(args.at(-1)).toBe("https://example.org/?a=1&b=2")
  expect(args.join(" ")).not.toMatch(
    /no-sandbox|ignore-cert|web-security|remote-debugging|open-url/,
  )
  expect(statSync(data).mode & 0o777).toBe(0o700)
})

test("rejects browser switches and multiple arguments from external launches", () => {
  expect(launch("--test-switch").code).toBe(2)
  expect(launch("https://example.org/", "--test-switch").code).toBe(2)
})

test("seeds the layout once and keeps later changes", () => {
  const config = join(data, "config/config.json")
  launch()
  expect(JSON.parse(readFileSync(config, "utf8")).settings.tabLayout).toBe("top")
  writeFileSync(config, '{"settings":{"tabLayout":"sidebar"}}')
  launch()
  expect(JSON.parse(readFileSync(config, "utf8")).settings.tabLayout).toBe("sidebar")
})

test("does not start without a known engine version", () => {
  writeFileSync(manifest, '{"chromium_version":"unknown"}')
  const { code, args } = launch()
  writeFileSync(manifest, '{"chromium_version":"159.0.8154.112"}')
  expect(code).not.toBe(0)
  expect(args).toEqual([""])
})

test("sets phone hints on secure origins, main pages included", () => {
  const [rule] = JSON.parse(readFileSync(join(import.meta.dir, "identity/rules.json"), "utf8"))
  const matches = new RegExp(rule.condition.regexFilter)
  for (const url of [
    "https://a.test/",
    "wss://a.test/",
    "http://127.0.0.1:8787/",
    "http://localhost/",
  ])
    expect(url).toMatch(matches)
  // Chromium sends no client hints to plain HTTP sites, so neither do we.
  for (const url of ["http://a.test/", "http://localhost.a.test/", "http://a.test/https://b.test/"])
    expect(url).not.toMatch(matches)
  expect(rule.condition.resourceTypes).toContain("main_frame")
  expect(
    rule.action.requestHeaders.map((h: { header: string; value: string }) => [h.header, h.value]),
  ).toEqual([
    ["sec-ch-ua-mobile", "?1"],
    ["sec-ch-ua-platform", '"Android"'],
  ])
})

afterAll(() => rmSync(root, { recursive: true }))

const reveal = readFileSync(join(import.meta.dir, "../../keyboard/reveal/reveal.js"), "utf8")

function resizeComposer(field: { scrollTop: number }, selection?: object) {
  const editor = {
    matches: () => true,
    getBoundingClientRect: () => ({ top: 7, height: 83 }),
    ...field,
  }
  let resize!: () => void
  runInNewContext(reveal, {
    innerHeight: 97,
    document: {
      activeElement: editor,
      getSelection: () => selection,
      elementFromPoint: () => null,
    },
    addEventListener: (_event: string, callback: () => void) => {
      resize = callback
    },
  })
  resize()
  return editor.scrollTop
}

test("a fixed rich editor reveals a clipped caret, including an empty line after Enter", () => {
  const line = { getBoundingClientRect: () => ({ top: 111, bottom: 134, height: 23 }) }
  const selection = {
    isCollapsed: true,
    rangeCount: 1,
    anchorNode: line,
    getRangeAt: () => ({ getBoundingClientRect: () => ({ height: 0 }) }),
  }
  const field = {
    isContentEditable: true,
    contains: (node: unknown) => node === line,
    clientTop: 1,
    clientHeight: 81,
    scrollHeight: 160,
    scrollTop: 20,
  }
  expect(resizeComposer(field, selection)).toBe(65)
  const above = { getBoundingClientRect: () => ({ top: 2, bottom: 24, height: 22 }) }
  expect(resizeComposer(field, { ...selection, getRangeAt: () => above })).toBe(14)
  expect(resizeComposer(field, { ...selection, isCollapsed: false })).toBe(20)
  expect(resizeComposer(field, { ...selection, anchorNode: {} })).toBe(20)
})

test("a textarea follows the end of a draft without pulling a middle edit to the bottom", () => {
  const field = {
    localName: "textarea",
    textLength: 50,
    selectionStart: 12,
    clientHeight: 81,
    scrollHeight: 160,
    scrollTop: 10,
  }
  expect(resizeComposer(field)).toBe(10)
  field.selectionStart = field.textLength
  expect(resizeComposer(field)).toBe(field.scrollHeight)
})

test("rechecks a covered input as the keyboard settles after rotation", () => {
  const scrolls: string[] = []
  const box = { left: 10, top: 0, width: 200, height: 52 }
  const field = {
    matches: () => true,
    getBoundingClientRect: () => box,
    contains: (node: unknown) => node === field,
    scrollIntoView: ({ block }: { block: string }) => scrolls.push(block),
  }
  let resize!: () => void
  const page = {
    innerHeight: 460,
    document: {
      activeElement: field,
      elementFromPoint: (_x: number, y: number) => (y < 40 ? {} : field),
    },
    addEventListener: (event: string, callback: () => void) => {
      if (event === "resize") resize = callback
    },
  }
  runInNewContext(reveal, page)
  page.innerHeight = 28 // Shorter than the field during rotation.
  resize()
  expect(scrolls).toEqual(["nearest"])
  page.innerHeight = 97 // The field now fits but sits behind the header.
  resize()
  expect(scrolls).toEqual(["nearest", "end"])
  box.top = 45
  page.innerHeight = 259 // Dismissing the keyboard leaves the visible field alone.
  resize()
  expect(scrolls).toEqual(["nearest", "end"])
})

test("the fixture serves by request headers, not window size", async () => {
  const fixture = Bun.spawn(
    ["python3", "-u", join(import.meta.dir, "fixture.py"), "--port", "0", "--log", "/dev/null"],
    { stdout: "pipe" },
  )
  try {
    const first = await fixture.stdout.getReader().read()
    const port = Number(new TextDecoder().decode(first.value).trim())
    expect(port).toBeGreaterThan(0)
    const get = async (headers: Record<string, string>) => {
      const response = await fetch(`http://127.0.0.1:${port}/`, { headers })
      return (await response.text()).match(/Server sent: (\w+)/)?.[1]
    }
    expect(await get({ "User-Agent": "X11; Linux" })).toBe("desktop")
    expect(await get({ "User-Agent": "Android Mobile" })).toBe("mobile")
    expect(await get({ "User-Agent": "Android Mobile", "Sec-CH-UA-Mobile": "?0" })).toBe("desktop")
  } finally {
    fixture.kill()
    await fixture.exited
  }
})
