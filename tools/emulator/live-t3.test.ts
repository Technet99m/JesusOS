import { expect, test } from "bun:test";
import { approvedRequest, testLiveT3 } from "./live-t3";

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

function conversation(
  options: { reject?: string; repeat?: boolean; lost?: boolean } = {},
) {
  const updates: string[] = [];
  const prompts: string[] = [];
  let turn = 0;
  const call = async ([op, line]: string[]) => {
    if (op === "install") return "Success";
    if (line.startsWith("cat /proc/"))
      return "boot 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1";
    if (line.startsWith("pm path")) {
      const app = line.endsWith("jelly") ? "Jelly" : "JesusAssistant";
      return "package:/product/app/" + app + "/" + app + ".apk";
    }
    if (line.startsWith("am instrument")) {
      const phase = line.match(/-e phase (\w+)/)![1];
      return (
        "INSTRUMENTATION_RESULT: result=PASS\nINSTRUMENTATION_RESULT: passed=" +
        phase +
        "\nINSTRUMENTATION_CODE: -1"
      );
    }
    let data = "ok";
    if (line.endsWith("claim"))
      data = encode(
        turn++ === 0
          ? first
          : options.repeat
            ? { ...second, id: first.id }
            : second,
      );
    else if (line.includes("--method update")) {
      const update = JSON.parse(
        Buffer.from(line.split("--arg ")[1], "base64url").toString(),
      );
      updates.push(update.status);
      if (options.reject === update.status) data = "none";
    } else throw Error("Unexpected guest command");
    return "Result: Bundle[{data=" + data + "}]";
  };
  const run = testLiveT3(
    "test",
    "lab",
    "ThreadCheck111111111111",
    "boot",
    call,
    () => {},
    {
      launch: async (prompt) => {
        prompts.push(prompt);
        if (options.lost) throw Error("private");
        return second.threadId;
      },
      send: async (id, prompt) => {
        expect(id).toBe(second.threadId);
        prompts.push(prompt);
      },
      read: async (id) => ({
        reply: "Riverstone",
        link: "t3-thread://v2/env/" + id,
        status: "completed",
      }),
    },
    async () => ({
      environmentId: "env",
      anchorThreadId: "anchor",
      workspace: "lab",
    }),
  );
  return { run, prompts, updates };
}

test("a fresh approval sends only the follow-up to the original thread", async () => {
  const { run, prompts, updates } = conversation();
  await run;
  expect(prompts).toHaveLength(2);
  expect(prompts[0]).toContain("Riverstone");
  expect(prompts[1]).not.toContain("Riverstone");
  expect(updates).toEqual(["running", "completed", "running", "completed"]);
});
test("a reused approval never dispatches", async () => {
  const { run, prompts } = conversation({ repeat: true });
  await expect(run).rejects.toThrow("Reused approval");
  expect(prompts).toHaveLength(1);
});
for (const reject of ["launch", "running", "completed"]) {
  test(
    "a lost " + reject + " acknowledgement cannot trigger a retry",
    async () => {
      const { run, prompts, updates } = conversation({
        reject,
        lost: reject === "launch",
      });
      await expect(run).rejects.toThrow("unconfirmed");
      expect(prompts).toHaveLength(1);
      expect(updates.at(-1)).toBe("unconfirmed");
      expect(updates).not.toContain("failed");
    },
  );
}
