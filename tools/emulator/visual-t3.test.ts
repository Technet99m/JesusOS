import { test, expect } from "bun:test";
import {
  focusedAssistant,
  challenge,
  visualPrompt,
  visualRequest,
} from "./visual-t3";

const path = "/lab/visual-xB12Xa/image.png";
const { page, order } = challenge();
const rgb = Buffer.alloc(27000);
for (let y = 0; y < 60; y++)
  for (let x = 0; x < 150; x++) {
    rgb.writeUIntBE(
      parseInt(order[Math.floor(x / 30)], 16),
      3 * (y * 150 + x),
      3,
    );
  }
const sample = {
  id: crypto.randomUUID(),
  rgb: rgb.toString("base64url"),
  source: "org.lineageos.jelly",
  instruction: "Name the colors from left to right.",
};
const encode = (parts: object) =>
  Buffer.from(JSON.stringify({ ...sample, ...parts })).toString("base64url");
test("randomized order is only in rendered pixels, and the host checks the phone's capture", () => {
  const request = visualRequest(encode({}), order, true);
  expect(request.rgb.equals(rgb)).toBe(true);
  expect(new Set(request.expected).size).toBe(5);
  const prompt = visualPrompt(path, sample.source);
  expect(prompt).toContain("Browser (org.lineageos.jelly)");
  expect(prompt).toContain(path);
  expect(prompt).not.toContain(request.expected.join(","));
  for (const hex of order) expect(prompt).not.toContain(hex);
  expect(page.replace(/<[^>]*>/g, "").trim()).toBe("Palette");
  expect(() => visualRequest(encode({}), [...order].reverse(), true)).toThrow(
    "differed",
  );
});
test("a picked or unattributed photo cannot impersonate an assist screenshot", () => {
  for (const source of ["picker", ""]) {
    expect(() => visualRequest(encode({ source }), order, true)).toThrow();
    expect(visualRequest(encode({ source }), order, false).source).toBe(source);
    expect(visualPrompt(path, source)).not.toContain("jelly");
  }
  for (const patch of [
    { source: "other" },
    { extra: "notes" },
    { instruction: "post this" },
    { id: "other" },
    { rgb: sample.rgb.slice(1) },
  ]) {
    expect(() => visualRequest(encode(patch), order, false)).toThrow();
  }
  expect(() => visualPrompt("/some file with text", sample.source)).toThrow();
});

test("the active window can name the full or abbreviated assistant class", () => {
  for (const name of [
    ".VisualActivity",
    "org.jesusos.assistant.VisualActivity",
  ]) {
    const title =
      "mCurrentFocus=Window{abcd u0 org.jesusos.assistant/" + name + "}";
    expect(focusedAssistant(title, "VisualActivity")).toBe(true);
    expect(focusedAssistant(title, "AssistActivity")).toBe(false);
    expect(focusedAssistant(title.replace("u0", "u10"), "VisualActivity")).toBe(
      false,
    );
  }
});
