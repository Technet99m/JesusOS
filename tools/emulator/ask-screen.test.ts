import { expect, test } from "bun:test";
import { bridge } from "./ask-screen";
import type { AskRequest } from "./ask-model";

const sample: AskRequest = {
  id: "61130864-f51b-4d98-8c83-de70996d301a",
  question: "What is in this image?",
  source: "Test",
  previousQuestion: "",
  previousAnswer: "",
  png: "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=",
};

function phone(question = sample.question) {
  let boot = "test";
  let state = "queued";
  let receipt = "completed";
  const writes: string[] = [];
  const command = async (args: string[], _ms?: number, input?: Uint8Array) => {
    const line = args.join(" ");
    if (line.includes("boot_id"))
      return (
        boot + " 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1"
      );
    if (line.includes("--method status")) {
      if (state !== "queued")
        expect(line.endsWith("--arg " + sample.id)).toBeTrue();
      return "Result: Bundle[{data=" + state + "}]";
    }
    if (line.includes("content read")) {
      expect(state).toBe("queued");
      state = "claimed";
      return JSON.stringify({ ...sample, question });
    }
    if (line.includes("content write")) {
      const result = JSON.parse(Buffer.from(input!).toString());
      expect(result.id).toBe(sample.id);
      expect(state).toBe("claimed");
      writes.push(result.answer);
      state = result.answer ? receipt : "failed";
      return "";
    }
    throw Error("Unexpected command");
  };
  return {
    command,
    writes,
    stop() {
      state = "stopped";
    },
    reboot() {
      boot = "other";
    },
    lose() {
      receipt = "unconfirmed";
    },
  };
}

test("rejected input and model failure answer only the matching claim", async () => {
  for (const question of ["\u3000", sample.question]) {
    const guest = phone(question);
    let calls = 0;
    await expect(
      bridge(guest.command, "test", async () => {
        calls++;
        throw Error("offline");
      }).deliver(),
    ).rejects.toThrow();
    expect(calls).toBe(question === sample.question ? 1 : 0);
    expect(guest.writes).toEqual([""]);
  }
});

test("Stop or reboot during connection prevents upload and late answers", async () => {
  for (const action of ["stop", "reboot"] as const) {
    const guest = phone();
    let sent = false;
    await expect(
      bridge(guest.command, "test", async (_r, guard) => {
        guest[action]();
        await guard!();
        sent = true;
        return "ignored";
      }).deliver(),
    ).rejects.toThrow();
    expect(sent).toBeFalse();
    expect(guest.writes).toEqual([]);
  }
});

test("only a positive per-request receipt counts as delivery", async () => {
  for (const lost of [true, false]) {
    const guest = phone();
    if (lost) guest.lose();
    const result = bridge(guest.command, "test", async (r, guard) => {
      expect(r).toEqual(sample);
      await guard!();
      return "answer";
    }).deliver();
    if (lost) await expect(result).rejects.toThrow("unconfirmed");
    else expect(await result).toBe("answer");
    expect(guest.writes).toEqual(["answer"]);
  }
});
