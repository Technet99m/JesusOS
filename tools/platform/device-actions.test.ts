// Cross-layer check of device actions. The real phone-mcp talks to the real Android endpoint,
// broker and approval question over the abstract socket, in a private namespace. Android's
// framework, the actions themselves and the user's card are simulated. Needs Linux.
import { afterAll, beforeAll, beforeEach, expect, test } from "bun:test";
import {
  appendFileSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  renameSync,
  rmSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

const jar = process.env.ANDROID_ALL_JAR;
const check = test.skipIf(!jar);
const root = join(import.meta.dir, "../..");
const fakes = join(import.meta.dir, "device-actions");
const initial = {
  trusted_runtime: 1,
  owner_foreground: 1,
  locked: 0,
  phone_use: 0,
  mailbox_granted: 1,
  mailbox_page: 0,
  mails: 3,
  deleted: 0,
  received: 0,
};
type Name = keyof typeof initial;
const thread = "01a2a46a-1433-77d0-af13-e4ab61bada7f";
const turn = "01a2a46a-145e-7833-8817-bc04ebc369f0";
const trash = { action: "mail.delete", args: { folder: "Trash" } };
let dir: string;
let phone: Bun.Subprocess<"pipe", "pipe", "inherit">;
let answers: (line: string) => void = () => {};
let listening = false;

function state() {
  const lines = readFileSync(join(dir, "state"), "utf8").trim().split("\n");
  return Object.fromEntries(
    lines.map((line) => [line.split("=")[0], Number(line.split("=")[1])]),
  ) as Record<Name, number>;
}
function setState(change: Partial<Record<Name, number>> = {}) {
  const lines = Object.entries({ ...initial, ...change });
  // In one step, because Android may be reading it.
  writeFileSync(
    join(dir, "state.new"),
    lines.map(([name, value]) => `${name}=${value}\n`).join(""),
  );
  renameSync(join(dir, "state.new"), join(dir, "state"));
}
function build(args: string[], cwd = root, env = {}) {
  const result = Bun.spawnSync(args, { cwd, env: { ...process.env, ...env } });
  expect(result.exitCode, result.stderr.toString()).toBe(0);
}
const rollout = () =>
  join(
    dir,
    `codex/sessions/2027/01/01/rollout-2027-01-01T10-00-00-${thread}.jsonl`,
  );
const event = (type: string) =>
  JSON.stringify({ type: "event_msg", payload: { type, turn_id: turn } }) +
  "\n";

beforeAll(async () => {
  if (!jar) return;
  dir = mkdtempSync(join(tmpdir(), "device-actions-"));
  mkdirSync(join(dir, "codex/sessions/2027/01/01"), { recursive: true });
  setState();
  const source = join(root, "apps/PhoneAgent/src/org/jesusos/phoneagent");
  const real = [
    "ActionsEndpoint",
    "ActionBroker",
    "ActionPolicy",
    "AskFirst",
    "Asks",
    "Consent",
    "DeviceAction",
    "Fields",
    "JsonLine",
    "OpenConsent",
    "Plan",
    "Refusal",
    "ThemeScope",
    "Upload",
  ].map((name) => join(source, name + ".java"));
  const fake = [...new Bun.Glob("**/*.java").scanSync(fakes)].map((file) =>
    join(fakes, file),
  );
  // The simulated classes come first. The library only fills in plain ones, such as Uri.
  build(
    ["javac", "--release", "17", "-nowarn", "-cp", jar, "-d", dir].concat(
      fake,
      real,
    ),
  );
  build(
    ["go", "build", "-buildvcs=false", "-o", join(dir, "phone-mcp"), "."],
    join(root, "tools/phone-agent"),
    { CGO_ENABLED: "0", GOPROXY: "off", GOTOOLCHAIN: "local" },
  );
  phone = Bun.spawn(
    [
      "java",
      "-Dstate=" + join(dir, "state"),
      "-Dsockets=" + dir,
      "-cp",
      dir + ":" + jar,
      "org.jesusos.phoneagent.Phone",
    ],
    { stdin: "pipe", stdout: "pipe", stderr: "inherit" },
  );
  void (async () => {
    let rest = "";
    for await (const chunk of phone.stdout) {
      rest += new TextDecoder().decode(chunk);
      const lines = rest.split("\n");
      rest = lines.pop()!;
      for (const line of lines)
        if (line === "listening") listening = true;
        else if (line.startsWith("card ")) answers(line.slice(5));
    }
  })();
  for (let n = 0; n < 200 && !listening; n++) await Bun.sleep(50);
  expect(listening).toBe(true);
}, 60000);

beforeEach(async () => {
  if (!jar) return;
  setState();
  writeFileSync(rollout(), event("task_started"));
  await card.gone();
});

afterAll(async () => {
  if (!dir) return;
  phone?.kill();
  await phone?.exited;
  rmSync(dir, { recursive: true });
});

interface Ask {
  id: string;
  seen: string;
  [name: string]: unknown;
}
// The signed assistant, which the agent cannot reach.
const card = {
  tell(line: string) {
    const reply = new Promise<string>((done) => (answers = done));
    phone.stdin.write(line + "\n");
    phone.stdin.flush();
    return reply;
  },
  look: async () => JSON.parse(await card.tell("look")) as Partial<Ask>,
  async asked() {
    for (let n = 0; n < 200; n++) {
      const ask = await card.look();
      if (ask.id) return ask as Ask;
      await Bun.sleep(25);
    }
    throw new Error("nobody was asked");
  },
  async gone() {
    for (let n = 0; n < 200 && (await card.look()).id; n++) await Bun.sleep(25);
    expect(await card.look()).toEqual({});
  },
  answer: (ask: Ask, how = "accept") =>
    card.tell(`answer ${ask.id} ${ask.seen} ${how}`),
};

// One chat with its own phone-mcp.
function chat(pin = "10000") {
  const guest = Bun.spawn(
    ["unshare", "--user", "--net", "--map-user=10000", "--map-group=10000"]
      .concat(process.execPath, join(fakes, "guest.ts"))
      .concat(dir, pin),
    {
      stdin: "pipe",
      stdout: "pipe",
      stderr: "inherit",
      env: { ...process.env, CODEX_HOME: join(dir, "codex") },
    },
  );
  const waiting = new Map<number, (result: any) => void>();
  void (async () => {
    let rest = "";
    for await (const chunk of guest.stdout) {
      rest += new TextDecoder().decode(chunk);
      const lines = rest.split("\n");
      rest = lines.pop()!;
      for (const line of lines) {
        const { id, result } = JSON.parse(line);
        const text = result.content[0].text;
        waiting.get(id)?.(result.isError ? { failed: text } : JSON.parse(text));
      }
    }
  })();
  let last = 0;
  const send = (message: object) => {
    guest.stdin.write(JSON.stringify({ jsonrpc: "2.0", ...message }) + "\n");
    guest.stdin.flush();
  };
  return {
    guest,
    call(name: string, args: object = {}) {
      const id = ++last;
      send({
        id,
        method: "tools/call",
        params: {
          name,
          arguments: args,
          _meta: {
            callId: "call-" + id,
            threadId: thread,
            "x-codex-turn-metadata": { turn_id: turn },
          },
        },
      });
      return new Promise<any>((done) => waiting.set(id, done));
    },
    cancel: (requestId = last) =>
      send({ method: "notifications/cancelled", params: { requestId } }),
    async close() {
      guest.stdin.end();
      expect(await guest.exited).toBe(0);
    },
  };
}

check("runs exactly what the user approved, once", async () => {
  const agent = chat();
  const result = agent.call("device_request", trash);
  const ask = await card.asked();
  expect(ask).toMatchObject({
    kind: "delete",
    title: "Delete this mail for good?",
    text: "Trash: 3 messages",
    app: "Mail · org.mail",
    call: expect.stringMatching(/^[0-9a-f]{64}$/),
    editable: false,
  });
  expect(state().deleted).toBe(0);
  expect(await card.tell("claim " + ask.id)).toBe("shown");
  expect(await card.answer(ask)).toBe("answered");
  expect(await result).toEqual({ deleted: 3 });
  // The same tap again, and the same request again.
  expect(await card.answer(ask)).toBe("stale");
  setState({ deleted: 3 });
  const again = agent.call("device_request", trash);
  const next = await card.asked();
  expect(next.seen).toBe(ask.seen);
  expect(await card.answer(ask)).toBe("stale");
  expect(await card.answer(next, "decline")).toBe("answered");
  expect((await again).failed).toContain("said no");
  expect(state()).toMatchObject({ mails: 3, deleted: 3 });
  await agent.close();
});

check("nothing but the card can answer", async () => {
  const agent = chat();
  const plain = await agent.call("device_run", trash);
  expect(plain.failed).toContain("device_request");
  expect(await card.look()).toEqual({});
  const approved = await agent.call("device_request", {
    ...trash,
    approved: true,
  });
  expect(approved.failed).toContain("Nothing was sent");
  const claimed = agent.call("device_request", {
    action: "mail.delete",
    args: { folder: "Trash", approved: true },
  });
  expect((await claimed).failed).toContain("did not accept");

  const result = agent.call("device_request", trash);
  const ask = await card.asked();
  expect(await card.answer({ ...ask, seen: "0".repeat(64) })).toBe("stale");
  expect(await card.answer(ask, "edit")).toBe("invalid");
  expect(await card.answer(ask, "always")).toBe("invalid");
  // Another chat cannot answer, and gets no second question meanwhile.
  const other = chat();
  expect((await other.call("device_request", trash)).failed).toContain(
    "Another question is open",
  );
  expect(state().deleted).toBe(0);
  await card.answer(ask, "decline");
  await result;
  await Promise.all([agent.close(), other.close()]);
});

check("a target that changed meanwhile is left alone", async () => {
  const agent = chat();
  const result = agent.call("device_request", trash);
  const ask = await card.asked();
  setState({ mails: 4 });
  expect(await card.answer(ask)).toBe("answered");
  expect((await result).failed).toContain("target changed");
  expect(state()).toMatchObject({ mails: 4, deleted: 0 });
  await agent.close();
});

check("a question ends with its call, its turn and its client", async () => {
  for (const end of ["call", "turn", "client"]) {
    writeFileSync(rollout(), event("task_started"));
    const agent = chat();
    void agent.call("device_request", trash);
    const ask = await card.asked();
    if (end === "call") agent.cancel();
    if (end === "turn") appendFileSync(rollout(), event("turn_aborted"));
    if (end === "client") agent.guest.kill("SIGKILL");
    await card.gone();
    expect(await card.answer(ask)).toBe("stale");
    expect(state().deleted).toBe(0);
    if (end !== "client") await agent.close();
  }
});

check("asks only an owner who can see it", async () => {
  for (const [change, reason] of [
    [{ locked: 1 }, "locked"],
    [{ owner_foreground: 0 }, "locked"],
    [{ phone_use: 1 }, "Phone Use task is running"],
    [{}, "nowhere to show"],
  ] as const) {
    setState(change);
    const agent = chat();
    // Nobody claims the last one, and Phone Use's own bar is off.
    const { failed } = await agent.call("device_request", trash);
    expect(failed).toContain(reason);
    expect(failed).toContain("Nothing was changed");
    expect(state().deleted).toBe(0);
    await agent.close();
  }
  // The phone locks before the answer.
  setState();
  const agent = chat();
  const result = agent.call("device_request", trash);
  const ask = await card.asked();
  setState({ locked: 1 });
  expect(await card.answer(ask)).not.toBe("answered");
  expect((await result).failed).toContain("locked");
  expect(state().deleted).toBe(0);
  await agent.close();
});

check(
  "names missing access and shows its page without granting it",
  async () => {
    setState({ mailbox_granted: 0 });
    const agent = chat();
    const { actions, consents } = await agent.call("device_actions");
    expect(actions).toEqual([
      expect.objectContaining({ action: "consent.open", asks_user: false }),
      expect.objectContaining({
        action: "mail.delete",
        asks_user: true,
        needs_consent: ["mailbox"],
      }),
      expect.objectContaining({ action: "packages.stage", asks_user: false }),
    ]);
    expect(consents).toEqual([
      {
        consent: "mailbox",
        how: "Turn on Mailbox in Settings.",
        granted: false,
      },
    ]);
    const refused = await agent.call("device_request", trash);
    expect(refused.failed).toContain("mailbox: Turn on Mailbox in Settings.");
    const open = { action: "consent.open", args: { consent: "mailbox" } };
    expect(await agent.call("device_run", open)).toMatchObject({
      requested: "mailbox",
    });
    expect(state()).toMatchObject({ mailbox_page: 1, mailbox_granted: 0 });
    expect(await card.look()).toEqual({});
    await agent.close();
  },
);

check("neither side serves an unexpected peer", async () => {
  const wrongPhone = chat("10001");
  expect((await wrongPhone.call("device_actions")).failed).toContain(
    "cannot be reached",
  );
  await wrongPhone.close();
  setState({ trusted_runtime: 0 });
  const stranger = chat();
  expect((await stranger.call("device_request", trash)).failed).toContain(
    "outcome is unknown",
  );
  expect(await card.look()).toEqual({});
  expect(state().deleted).toBe(0);
  await stranger.close();
});

check("sends a file only after Android agreed to take it", async () => {
  const agent = chat();
  const path = join(dir, "notes.apk");
  writeFileSync(path, "x".repeat(5000));
  expect(await agent.call("device_stage_apk", { path })).toEqual({
    file: "notes.apk",
    size: 5000,
  });
  expect(state().received).toBe(5000);
  setState({ mailbox_granted: 0 });
  const missing = await agent.call("device_stage_apk", { path });
  expect(missing.failed).toContain("Turn on Mailbox in Settings.");
  setState({ owner_foreground: 0 });
  expect((await agent.call("device_stage_apk", { path })).failed).toContain(
    "locked",
  );
  expect(state().received).toBe(0);
  const folder = await agent.call("device_stage_apk", { path: dir });
  expect(folder.failed).toContain("cannot read a file");
  // Without the file there is nothing to take.
  const plain = { action: "packages.stage", args: { file: "notes.apk" } };
  setState();
  expect((await agent.call("device_run", plain)).failed).toContain("no_file");
  expect(await card.look()).toEqual({});
  await agent.close();
});
