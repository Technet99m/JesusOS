// One live thread in one supplied project, through the installed `t3 thread`
// CLI (JSON shapes checked against 0.1.18). Prompts travel over stdin, never in
// argv. Errors carry fixed codes only: CLI output may hold private text.

export type CliResult = { code: number; stdout: string };
export type CliRunner = (
  cmd: string[],
  input: string,
  timeoutMs: number,
) => Promise<CliResult>;
export type LiveRead = { status: string; reply: string; link: string };

export class T3CliError extends Error {
  constructor(readonly code: string) {
    super(`t3 cli: ${code}`);
    this.name = "T3CliError";
  }
}

const writeTimeoutMs = 60_000;
const readTimeoutMs = 30_000;
const killAfterMs = 2_000;
const maxStdout = 4 * 1024 * 1024;
const maxPrompt = 20_000;

// The CLI also accepts paths here. Only an id can name the isolated project.
const projectPattern =
  /^(?:[a-z][a-z0-9-]*:)?[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i;
const idPattern = /^[A-Za-z0-9][A-Za-z0-9._:-]{0,199}$/;
const slugPattern = /^[A-Za-z0-9][A-Za-z0-9._:/@[\]-]{0,199}$/;
const ended = new Set(["completed", "failed", "cancelled", "interrupted"]);
const statuses = new Set([
  ...ended,
  "preparing",
  "queued",
  "starting",
  "running",
  "waiting",
  "rolled_back",
]);

export const runCli: CliRunner = async (cmd, input, timeoutMs) => {
  const child = Bun.spawn(cmd, {
    stdin: Buffer.from(input),
    stdout: "pipe",
    stderr: "ignore",
  });
  // SIGTERM first, so the CLI can revoke its short-lived session.
  const stop = () => {
    child.kill("SIGTERM");
    const hard = setTimeout(() => child.kill("SIGKILL"), killAfterMs);
    void child.exited.then(() => clearTimeout(hard));
  };
  const collect = async () => {
    const chunks: Uint8Array[] = [];
    let size = 0;
    for await (const chunk of child.stdout) {
      size += chunk.length;
      if (size > maxStdout) {
        stop();
        throw new T3CliError("output-too-large");
      }
      chunks.push(chunk);
    }
    return {
      code: await child.exited,
      stdout: Buffer.concat(chunks).toString("utf8"),
    };
  };
  let timer: ReturnType<typeof setTimeout> | undefined;
  const timeout = new Promise<never>((_, reject) => {
    timer = setTimeout(() => {
      stop();
      reject(new T3CliError("timeout"));
    }, timeoutMs);
  });
  try {
    return await Promise.race([collect(), timeout]);
  } finally {
    clearTimeout(timer);
  }
};

function record(value: unknown): Record<string, unknown> {
  if (typeof value !== "object" || value === null || Array.isArray(value))
    throw new T3CliError("unexpected-output");
  return value as Record<string, unknown>;
}

function runIdOrNull(value: unknown): string | null {
  if (value === null) return null;
  if (typeof value !== "string" || !value)
    throw new T3CliError("unexpected-output");
  return value;
}

function checkInput(prompt: string, requestId: string) {
  if (!prompt.trim() || prompt.length > maxPrompt)
    throw new T3CliError("invalid-prompt");
  if (!idPattern.test(requestId)) throw new T3CliError("invalid-request-id");
}

type Write<T> = { requestId: string; prompt: string; result: Promise<T> };

export class T3Cli {
  private started?: Write<string>;
  private threadId?: string;
  // The run whose answer read() may return. Null until the server names it.
  private runId: string | null = null;
  private readonly olderRuns = new Set<string>();
  private readonly sends = new Map<string, Write<void>>();
  private sending = false;
  private sendLost = false;
  private generation = 0;

  constructor(
    private readonly projectId: string,
    private readonly provider: string,
    private readonly model: string,
    private readonly runner: CliRunner = runCli,
  ) {
    if (!projectPattern.test(projectId))
      throw new T3CliError("invalid-project-id");
    if (!slugPattern.test(provider)) throw new T3CliError("invalid-provider");
    if (!slugPattern.test(model)) throw new T3CliError("invalid-model");
  }

  // One launch per instance. The CLI has no idempotency key, so a launch whose
  // outcome is unknown stays rejected instead of risking a second thread.
  async launch(prompt: string, requestId: string): Promise<string> {
    checkInput(prompt, requestId);
    if (this.started) {
      if (
        this.started.requestId !== requestId ||
        this.started.prompt !== prompt
      )
        throw new T3CliError("already-launched");
      return this.started.result;
    }
    const result = this.start(prompt, requestId);
    this.started = { requestId, prompt, result };
    return result;
  }

  // Resolves once the server has accepted the follow-up as a new run. A repeat
  // with the same request id and prompt returns the first outcome.
  async send(
    threadId: string,
    prompt: string,
    requestId: string,
  ): Promise<void> {
    this.checkThread(threadId);
    checkInput(prompt, requestId);
    const earlier = this.sends.get(requestId);
    if (earlier) {
      if (earlier.prompt !== prompt)
        throw new T3CliError("request-id-conflict");
      return earlier.result;
    }
    if (this.started?.requestId === requestId)
      throw new T3CliError("request-id-conflict");
    if (this.sendLost) throw new T3CliError("send-unconfirmed");
    if (this.sending) throw new T3CliError("thread-busy");
    this.sending = true;
    this.generation++;
    const result = this.followUp(threadId, prompt, requestId).finally(() => {
      this.sending = false;
    });
    this.sends.set(requestId, { requestId, prompt, result });
    return result;
  }

  // Status and reply always describe the newest accepted prompt. The reply is
  // empty until that prompt's own run has completed.
  async read(threadId: string): Promise<LiveRead> {
    this.checkThread(threadId);
    if (this.sendLost) throw new T3CliError("send-unconfirmed");
    if (this.sending) return { status: "queued", reply: "", link: "" };
    const generation = this.generation;
    const result = await this.show(threadId);
    // A follow-up began while this read was in flight: its answer is stale.
    if (generation !== this.generation)
      return { status: "queued", reply: "", link: result.link };
    return result;
  }

  private checkThread(threadId: string) {
    if (!this.threadId || threadId !== this.threadId)
      throw new T3CliError("unknown-thread");
  }

  private async start(prompt: string, requestId: string): Promise<string> {
    try {
      const receipt = await this.json(
        [
          "start",
          "--json",
          "--title",
          `JesusOS live ${requestId}`,
          "--provider",
          this.provider,
          "--model",
          this.model,
          this.projectId,
          "-",
        ],
        prompt,
        writeTimeoutMs,
      );
      const threadId = receipt.threadId;
      if (
        typeof threadId !== "string" ||
        !idPattern.test(threadId) ||
        receipt.projectId !== this.projectId
      )
        throw new T3CliError("unexpected-output");
      this.runId = runIdOrNull(receipt.runId);
      this.threadId = threadId;
      return threadId;
    } catch {
      throw new T3CliError("launch-unconfirmed");
    }
  }

  private async followUp(threadId: string, prompt: string, requestId: string) {
    let previous: string;
    try {
      // Sending to a waiting thread would answer its question instead, and a
      // busy one would queue. Neither is a clean follow-up.
      const { status } = await this.show(threadId);
      if (!ended.has(status) || this.runId === null)
        throw new T3CliError("thread-busy");
      previous = this.runId;
    } catch (error) {
      // Nothing was sent, so the same request may be tried again.
      this.sends.delete(requestId);
      throw error;
    }
    try {
      const receipt = await this.json(
        ["send", "--json", threadId, "-"],
        prompt,
        writeTimeoutMs,
      );
      const runId = runIdOrNull(receipt.runId);
      if (
        receipt.threadId !== threadId ||
        runId === null ||
        runId === previous ||
        this.olderRuns.has(runId) ||
        (receipt.delivery !== "started" && receipt.delivery !== "queued")
      )
        throw new T3CliError("unexpected-output");
      this.olderRuns.add(previous);
      this.runId = runId;
    } catch {
      this.sendLost = true;
      throw new T3CliError("send-unconfirmed");
    }
  }

  private async show(threadId: string): Promise<LiveRead> {
    const output = await this.json(
      ["show", "--json", "--messages", "20", threadId],
      "",
      readTimeoutMs,
    );
    const thread = record(output.thread);
    if (
      thread.threadId !== threadId ||
      thread.projectId !== this.projectId ||
      !Array.isArray(output.messages)
    )
      throw new T3CliError("unexpected-output");
    let link = "";
    if (typeof thread.link === "string") {
      const ref = thread.link.match(
        /t3-thread:\/\/v2\/([\w-]+)\/([a-zA-Z0-9:_.-]+)/,
      );
      if (ref && ref[2] === threadId) link = ref[0];
      // The local CLI also returns app links with URL-encoded thread IDs.
      const web =
        /^https:\/\/app\.t3\.codes\/threads\/([0-9a-f-]{36})\/([^/?#]+)$/.exec(
          thread.link,
        );
      if (web && web[2] === encodeURIComponent(threadId))
        link = "t3-thread://v2/" + web[1] + "/" + threadId;
    }
    const latest = runIdOrNull(thread.latestRunId);
    // A new thread's first visible run is the launch run.
    this.runId ??= latest;
    if (latest === null || this.olderRuns.has(latest))
      return { status: "queued", reply: "", link };
    // Someone else, or a background wake, started a later run. `show` no longer
    // tells how ours ended, so do not present anything as its answer.
    if (latest !== this.runId) return { status: "superseded", reply: "", link };
    if (typeof thread.status !== "string" || !statuses.has(thread.status))
      throw new T3CliError("unexpected-output");
    if (
      typeof thread.pendingRequestCount === "number" &&
      thread.pendingRequestCount > 0
    )
      return { status: "waiting", reply: "", link };
    if (thread.status !== "completed")
      return { status: thread.status, reply: "", link };
    let reply = "";
    for (const value of output.messages) {
      const message = record(value);
      if (message.role !== "assistant" || message.runId !== this.runId)
        continue;
      if (typeof message.text !== "string")
        throw new T3CliError("unexpected-output");
      if (message.text.trim()) reply = message.text;
    }
    return { status: "completed", reply, link };
  }

  private async json(args: string[], input: string, timeoutMs: number) {
    let result: CliResult;
    try {
      result = await this.runner(["t3", "thread", ...args], input, timeoutMs);
    } catch (error) {
      if (error instanceof T3CliError) throw error;
      throw new T3CliError("run-failed");
    }
    if (result.code !== 0) throw new T3CliError("command-failed");
    let value: unknown;
    try {
      value = JSON.parse(result.stdout);
    } catch {
      throw new T3CliError("unexpected-output");
    }
    return record(value);
  }
}
