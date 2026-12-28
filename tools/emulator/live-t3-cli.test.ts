import { expect, test } from "bun:test";
import { runCli, T3Cli, type CliResult } from "./live-t3-cli";

const project = "11111111-2222-4333-8444-555555555555";
const thread = "mcp:launch:abc123";
const link = `t3-thread://v2/env/${thread}`;
const secret = "private-value";

type Call = { cmd: string[]; input: string; timeoutMs: number };
type Step = unknown | (() => CliResult | Promise<CliResult>);

function harness(...steps: Step[]) {
  const calls: Call[] = [];
  const cli = new T3Cli(
    project,
    "claude",
    "model-1",
    async (cmd, input, timeoutMs) => {
      calls.push({ cmd, input, timeoutMs });
      if (!steps.length) throw Error("Unexpected call");
      const step = steps.shift();
      return typeof step === "function"
        ? step()
        : { code: 0, stdout: JSON.stringify(step) };
    },
  );
  return { cli, calls };
}

const launched = (runId: string | null = "run-1") => ({
  threadId: thread,
  projectId: project,
  runId,
});
const sent = (runId = "run-2", delivery = "started") => ({
  threadId: thread,
  runId,
  delivery,
});
const said = (runId: string, text: string, role = "assistant") => ({
  role,
  runId,
  text,
});
const shown = (
  latestRunId: string | null,
  status: string,
  messages: unknown[] = [],
  extra: object = {},
) => ({
  thread: {
    threadId: thread,
    projectId: project,
    title: "t",
    link: `[t](${link})`,
    latestRunId,
    status,
    pendingRequestCount: 0,
    ...extra,
  },
  messages,
  error: null,
});
const first = shown("run-1", "completed", [said("run-1", "First")]);

test("launches with fixed arguments and the prompt on stdin", async () => {
  const { cli, calls } = harness(launched());
  const prompt = "--wait $(id) `id`; text";
  expect(await cli.launch(prompt, "req-1")).toBe(thread);
  expect(calls).toEqual([
    {
      cmd: [
        "t3",
        "thread",
        "start",
        "--json",
        "--title",
        "JesusOS live req-1",
        "--provider",
        "claude",
        "--model",
        "model-1",
        project,
        "-",
      ],
      input: prompt,
      timeoutMs: 60_000,
    },
  ]);
});

test("launches once, even after an unknown outcome", async () => {
  const ok = harness(launched());
  await Promise.all([ok.cli.launch("Hi", "a"), ok.cli.launch("Hi", "a")]);
  await expect(ok.cli.launch("Hi", "b")).rejects.toThrow("already-launched");
  expect(ok.calls).toHaveLength(1);

  const lost = harness(() => {
    throw Error(secret);
  });
  for (let i = 0; i < 2; i++)
    await expect(lost.cli.launch("Hi", "a")).rejects.toThrow(
      /^t3 cli: launch-unconfirmed$/,
    );
  expect(lost.calls).toHaveLength(1);
});

test("rejects a launch receipt for another project", async () => {
  const { cli } = harness({ ...launched(), projectId: "other" });
  await expect(cli.launch("Hi", "a")).rejects.toThrow("launch-unconfirmed");
  await expect(cli.read(thread)).rejects.toThrow("unknown-thread");
});

test("rejects paths, flags and blank input before running anything", async () => {
  for (const bad of [".", "/root/dev", "--json", ""])
    expect(() => new T3Cli(bad, "claude", "m")).toThrow("invalid-project-id");
  expect(() => new T3Cli(project, "--wait", "m")).toThrow("invalid-provider");
  expect(() => new T3Cli(project, "claude", "-m")).toThrow("invalid-model");
  const { cli, calls } = harness();
  await expect(cli.launch(" ", "a")).rejects.toThrow("invalid-prompt");
  await expect(cli.launch("Hi", "a b")).rejects.toThrow("invalid-request-id");
  await expect(cli.read(thread)).rejects.toThrow("unknown-thread");
  expect(calls).toHaveLength(0);
});

test("touches only the thread it launched", async () => {
  const { cli, calls } = harness(launched());
  await cli.launch("Hi", "a");
  await expect(cli.read("other")).rejects.toThrow("unknown-thread");
  await expect(cli.send("other", "Hi", "b")).rejects.toThrow("unknown-thread");
  expect(calls).toHaveLength(1);
});

test("hides partial text and returns the last completed answer", async () => {
  const messages = [
    said("run-1", "Hi", "user"),
    said("run-1", "Working"),
    said("run-1", "Done"),
    said("run-1", ""),
  ];
  const { cli, calls } = harness(
    launched(),
    shown("run-1", "running", messages),
    shown("run-1", "completed", messages),
  );
  await cli.launch("Hi", "a");
  expect(await cli.read(thread)).toEqual({
    status: "running",
    reply: "",
    link,
  });
  expect(await cli.read(thread)).toEqual({
    status: "completed",
    reply: "Done",
    link,
  });
  expect(calls[1]).toEqual({
    cmd: ["t3", "thread", "show", "--json", "--messages", "20", thread],
    input: "",
    timeoutMs: 30_000,
  });
});

test("learns the launch run when the receipt has none", async () => {
  const { cli } = harness(launched(null), shown(null, "idle"), first);
  await cli.launch("Hi", "a");
  expect((await cli.read(thread)).status).toBe("queued");
  expect((await cli.read(thread)).reply).toBe("First");
});

test("never shows the first answer as the follow-up's", async () => {
  const old = said("run-1", "First");
  const { cli, calls } = harness(
    launched(),
    first,
    sent("run-2", "queued"),
    first,
    shown("run-2", "running", [old, said("run-2", "Part")]),
    shown("run-2", "completed", [old]),
    shown("run-2", "completed", [old, said("run-2", "Second")]),
  );
  await cli.launch("Hi", "a");
  await cli.send(thread, "More", "b");
  expect(calls[2]).toEqual({
    cmd: ["t3", "thread", "send", "--json", thread, "-"],
    input: "More",
    timeoutMs: 60_000,
  });
  expect(await cli.read(thread)).toMatchObject({ status: "queued", reply: "" });
  expect(await cli.read(thread)).toMatchObject({
    status: "running",
    reply: "",
  });
  expect(await cli.read(thread)).toMatchObject({
    status: "completed",
    reply: "",
  });
  expect(await cli.read(thread)).toMatchObject({
    status: "completed",
    reply: "Second",
  });
});

test("discards a read that a follow-up overtakes", async () => {
  const late = Promise.withResolvers<CliResult>();
  const { cli } = harness(launched(), () => late.promise, first, sent());
  await cli.launch("Hi", "a");
  const reading = cli.read(thread);
  const sending = cli.send(thread, "More", "b");
  expect(await cli.read(thread)).toMatchObject({ status: "queued", reply: "" });
  await sending;
  late.resolve({ code: 0, stdout: JSON.stringify(first) });
  expect(await reading).toMatchObject({ status: "queued", reply: "" });
});

test("does not send to a busy or waiting thread, and allows a retry", async () => {
  const { cli, calls } = harness(
    launched(),
    shown("run-1", "running"),
    shown("run-1", "completed", [], { pendingRequestCount: 1 }),
    first,
    sent(),
  );
  await cli.launch("Hi", "a");
  for (let i = 0; i < 2; i++)
    await expect(cli.send(thread, "More", "b")).rejects.toThrow("thread-busy");
  await cli.send(thread, "More", "b");
  await cli.send(thread, "More", "b");
  await expect(cli.send(thread, "Else", "b")).rejects.toThrow(
    "request-id-conflict",
  );
  expect(calls.filter(({ cmd }) => cmd[2] === "send")).toHaveLength(1);
});

test("an unconfirmed follow-up is not repeated and blocks reads", async () => {
  const bad: Step[] = [
    () => ({ code: 1, stdout: secret }),
    () => ({ code: 0, stdout: secret }),
    { threadId: thread, requestId: "q", delivery: "answered" },
    sent("run-1"),
    sent("run-2", "steered"),
  ];
  for (const step of bad) {
    const { cli, calls } = harness(launched(), first, step);
    await cli.launch("Hi", "a");
    for (const id of ["b", "b", "c"])
      await expect(cli.send(thread, "More", id)).rejects.toThrow(
        /^t3 cli: send-unconfirmed$/,
      );
    await expect(cli.read(thread)).rejects.toThrow("send-unconfirmed");
    expect(calls).toHaveLength(3);
  }
});

test("withholds text once an unrelated run is latest", async () => {
  const { cli } = harness(
    launched(),
    shown("run-9", "completed", [said("run-1", "First"), said("run-9", "No")]),
  );
  await cli.launch("Hi", "a");
  expect(await cli.read(thread)).toMatchObject({
    status: "superseded",
    reply: "",
  });
});

test("read failures expose fixed codes only and can be retried", async () => {
  const { cli } = harness(
    launched(),
    () => {
      throw Error(secret);
    },
    () => ({ code: 1, stdout: secret }),
    () => ({ code: 0, stdout: secret }),
    shown("run-1", secret),
    shown("run-1", "completed", [], { threadId: "other" }),
    first,
  );
  await cli.launch("Hi", "a");
  for (const code of [
    "run-failed",
    "command-failed",
    "unexpected-output",
    "unexpected-output",
    "unexpected-output",
  ])
    await expect(cli.read(thread)).rejects.toThrow(
      new RegExp(`^t3 cli: ${code}$`),
    );
  expect((await cli.read(thread)).reply).toBe("First");
});

// These start only this Bun binary, never t3.
test("the default runner passes stdin and bounds time and output", async () => {
  const bun = (code: string) => [process.execPath, "-e", code];
  expect(
    await runCli(
      bun("process.stdout.write(await Bun.stdin.text()); process.exitCode = 3"),
      "$(id)",
      10_000,
    ),
  ).toEqual({ code: 3, stdout: "$(id)" });
  await expect(
    runCli(bun("setInterval(() => {}, 1000)"), "", 200),
  ).rejects.toThrow("timeout");
  await expect(
    runCli(bun("process.stdout.write('x'.repeat(5e6))"), "", 10_000),
  ).rejects.toThrow("output-too-large");
}, 30_000);

test("authenticate hosted thread references before converting to a phone link", async () => {
  const env = crypto.randomUUID();
  const web =
    "https://app.t3.codes/threads/" + env + "/" + encodeURIComponent(thread);
  for (const [url, expected] of [
    [web, "t3-thread://v2/" + env + "/" + thread],
    [web + "-other", ""],
    [web.replace("app.t3.codes", "other.invalid"), ""],
  ]) {
    const { cli } = harness(
      launched(),
      shown("run-1", "completed", [said("run-1", "First")], { link: url }),
    );
    await cli.launch("Hi", "a");
    expect((await cli.read(thread)).link).toBe(expected);
  }
});
