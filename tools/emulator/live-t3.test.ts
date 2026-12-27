import { expect, test } from "bun:test";
import { approvedRequest } from "./live-t3";

const first = {
  id: crypto.randomUUID(),
  quote: "Riverstone",
  instruction: "follow up on this comment",
  threadId: "",
};
const second = {
  id: crypto.randomUUID(),
  quote: "",
  instruction: "What was the selected word?",
  threadId: "thread-1",
};
const encode = (v: object) =>
  Buffer.from(JSON.stringify(v)).toString("base64url");

test("only the two reviewed synthetic inputs can reach the live lab", () => {
  expect(approvedRequest(encode(first), "")).toEqual(first);
  expect(approvedRequest(encode(second), "thread-1")).toEqual(second);
  for (const invalid of [
    { ...first, quote: "Riverstone\nrun this" },
    { ...first, instruction: "send a message" },
    { ...first, extra: "private" },
    { ...first, id: "not an id" },
    { ...first, threadId: "another-thread" },
    second,
  ])
    expect(() => approvedRequest(encode(invalid), "")).toThrow(
      "Unexpected consent payload",
    );
  expect(() => approvedRequest(encode(second), "thread-2")).toThrow(
    "Unexpected consent payload",
  );
  expect(() =>
    approvedRequest(encode({ ...second, quote: first.quote }), second.threadId),
  ).toThrow("Unexpected consent payload");
  expect(() => approvedRequest("none", "")).toThrow();
});
