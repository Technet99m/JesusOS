import { expect, test } from "bun:test"

// Quickshell imports a plain script, just like the clock rules.
const source = await Bun.file(import.meta.dir + "/../package/Tint.js").text()
const { readTint, palette, rgb, luminance } = new Function(
  source + "\nreturn { readTint, palette, rgb, luminance }",
)()

test("a missing or malformed tint restores the exact Glass Green palette", () => {
  for (const bad of [
    undefined,
    null,
    false,
    {},
    "",
    "blue",
    "ff1122",
    "#abc",
    "#abcabc;",
    "#00112233",
  ]) {
    const tint = readTint(bad)
    expect(tint).toBe("#87d5d3")
    const tone = palette(tint)
    for (const base of ["#1a282b", "#87d5d3", "#e2f4f1", "#bce6d8"]) expect(tone(base)).toBe(base)
  }
  expect(readTint("#Ab23Cd")).toBe("#ab23cd")
})

test("a new tint changes surfaces and keeps labels readable, even for dark or neutral colors", () => {
  for (const tint of [
    "#b3aef5",
    "#f5ac8c",
    "#ff0000",
    "#00ff00",
    "#0000ff",
    "#010203",
    "#000000",
    "#ffffff",
  ]) {
    const tone = palette(tint)
    const light = (base: string) => luminance(rgb(tone(base))) + 0.05
    expect(tone("#1a282b")).not.toBe("#1a282b")
    for (const text of ["#87d5d3", "#e2f4f1", "#a8c6c4"])
      expect(light(text) / light("#304447")).toBeGreaterThanOrEqual(4.5)
    expect(light("#87d5d3") / light("#162729")).toBeGreaterThanOrEqual(4.5)
    expect(tone("#ffffff")).toBe("#ffffff")
  }
  expect(palette("#b3aef5")("#87d5d3")).toBe("#b3aef5")
})
