// Stands in for Codex CLI 0.180.0 behind a test T3 server. run.sh starts it with Bun.
// Speaks `codex app-server` on stdio. No network, account or model: every answer is fixed text.
import {
  appendFileSync,
  mkdirSync,
  readFileSync,
  renameSync,
  writeFileSync,
} from "node:fs";
import { createInterface } from "node:readline";

const VERSION = "0.180.0",
  MODEL = "gpt-6.3-astra"; // T3 0.1.18's own default model
const STEP = 500,
  SLOW_STEP = 10_000; // ms between fragments
// T3 0.1.18 publishes a reply paragraph by paragraph, so each fragment is one paragraph.
const FIRST = [
  "Studio reply one: hello from the remote Studio backend.",
  "Fragment 2 of 10: the amber lamp is on.",
  "Fragment 3 of 10: the easel faces north.",
  "Fragment 4 of 10: three brushes are drying.",
  "Fragment 5 of 10: the kiln is cold.",
  "Fragment 6 of 10: a blue sketch is pinned up.",
  "Fragment 7 of 10: the clay is wrapped.",
  "Fragment 8 of 10: the window is open.",
  "Fragment 9 of 10: the radio is off.",
  "End of Studio reply one.",
];
const SECOND = [
  "Studio reply two: this is the follow-up answer.",
  "Step 2 of 10: move the canvas to the rack.",
  "Step 3 of 10: label it Harbor.",
  "Step 4 of 10: mix green with ochre.",
  "Step 5 of 10: test it on scrap paper.",
  "Step 6 of 10: wait for the first coat.",
  "Step 7 of 10: add the second coat.",
  "Step 8 of 10: sign the lower corner.",
  "Step 9 of 10: photograph the result.",
  "End of Studio reply two.",
];
const later = (n: number) => [
  `Studio reply ${n}: another synthetic answer.`,
  ...Array.from({ length: 8 }, (_, i) => `Note ${i + 2} of 10 for reply ${n}.`),
  `End of Studio reply ${n}.`,
];

type Thread = {
  model: string;
  id: string;
  cwd: string;
  created: number;
  turns: number;
};
const args = process.argv.slice(2);
const journey = args.includes("--draft");
if (args.includes("--version") || args.includes("-V")) {
  console.log(`codex-cli ${VERSION}`);
  process.exit(0);
}
if (!args.includes("app-server")) {
  console.error("fixture provider: only app-server is implemented");
  process.exit(2);
}

const home = process.env.CODEX_HOME || `${process.env.HOME}/.codex`,
  dir = `${home}/fixture`;
mkdirSync(dir, { recursive: true, mode: 0o700 });
const say = (o: object) => process.stdout.write(JSON.stringify(o) + "\n");
const note = (method: string, params: object) => say({ method, params });
const uuid = () => Bun.randomUUIDv7();
const sec = () => Math.floor(Date.now() / 1000);
const file = (id: string) => `${dir}/${id}.json`;
const save = (t: Thread) => {
  writeFileSync(file(t.id) + ".new", JSON.stringify(t), { mode: 0o600 });
  renameSync(file(t.id) + ".new", file(t.id));
};
// What T3 lets this turn do without asking. Read by checkAccess. Holds no message text.
const receipt = (p: any) =>
  appendFileSync(
    `${dir}/access.jsonl`,
    JSON.stringify({
      // Full access names the few things that may still ask, and sends no word such as "never".
      approval:
        typeof p.approvalPolicy === "string"
          ? p.approvalPolicy
          : Object.entries(p.approvalPolicy?.granular ?? {})
              .filter(([, asks]) => asks)
              .map(([name]) => name)
              .join(","),
      sandbox: p.sandboxPolicy?.type ?? p.sandbox ?? null,
    }) + "\n",
    { mode: 0o600 },
  );
const load = (id: unknown): Thread | null => {
  if (typeof id !== "string" || !/^[0-9a-f-]{36}$/.test(id)) return null;
  try {
    return JSON.parse(readFileSync(file(id), "utf8"));
  } catch {
    return null;
  }
};
const view = (t: Thread) => ({
  id: t.id,
  sessionId: t.id,
  forkedFromId: null,
  parentThreadId: null,
  preview: "",
  ephemeral: false,
  section: null,
  sectionEnteredAt: null,
  projectId: null,
  historyMode: "legacy",
  modelProvider: "openai",
  model: t.model,
  reasoningEffort: "low",
  createdAt: t.created,
  updatedAt: sec(),
  recencyAt: null,
  status: { type: "idle" },
  path: file(t.id),
  cwd: t.cwd,
  cliVersion: VERSION,
  originator: null,
  source: "appServer",
  threadSource: null,
  agentNickname: null,
  agentRole: null,
  gitInfo: null,
  name: null,
  turns: [],
});
const opened = (t: Thread) => ({
  thread: view(t),
  model: t.model,
  modelProvider: "openai",
  serviceTier: null,
  disabledPluginIds: [],
  cwd: t.cwd,
  instructionSources: [],
  approvalPolicy: "untrusted",
  approvalsReviewer: "user",
  sandbox: { type: "readOnly", networkAccess: false },
  reasoningEffort: "low",
  collaborationMode: null,
  turnsBackwardsCursor: null,
  itemsBackwardsCursor: null,
});
const turn = (id: string, status: string, began: number) => ({
  id,
  clientTurnId: null,
  rootTurnId: id,
  items: [],
  itemsView: "notLoaded",
  status,
  error: null,
  startedAt: Math.floor(began / 1000),
  completedAt: status === "inProgress" ? null : sec(),
  durationMs: status === "inProgress" ? null : Date.now() - began,
});

// Requests to the client and their replies.
const asked = new Map<string, (result: any) => void>();
const ask = (method: string, params: object, stop: AbortSignal) =>
  new Promise<any>((done) => {
    const id = uuid();
    asked.set(id, done);
    stop.addEventListener("abort", () => done(null), { once: true });
    say({ id, method, params });
  }).finally(() => asked.clear());

// A plan, a command that needs approval, and a question. Sent by TestCardAskRealServer.
async function work(
  ids: { threadId: string; turnId: string },
  cwd: string,
  stop: AbortSignal,
) {
  const plan = (first: string, second: string) =>
    note("turn/plan/updated", {
      ...ids,
      explanation: null,
      plan: [
        { step: "Read the list", status: first },
        { step: "Ask about the color", status: second },
      ],
    });
  plan("inProgress", "pending");
  const id = uuid(),
    command = "cat shopping.txt";
  const item = (status: string, output: string | null) => ({
    type: "commandExecution",
    id,
    command,
    cwd,
    processId: null,
    source: "agent",
    status,
    commandActions: [],
    aggregatedOutput: output,
    exitCode: output === null ? null : 0,
    durationMs: output === null ? null : 5,
  });
  note("item/started", {
    ...ids,
    item: item("inProgress", null),
    startedAtMs: Date.now(),
  });
  const approval = await ask(
    "item/commandExecution/requestApproval",
    {
      ...ids,
      itemId: id,
      command,
      cwd,
      reason: "Needs the list",
      startedAtMs: Date.now(),
    },
    stop,
  );
  const allowed = approval?.decision === "accept";
  note("item/completed", {
    ...ids,
    item: item(
      allowed ? "completed" : "declined",
      allowed ? "private output of the command" : null,
    ),
    completedAtMs: Date.now(),
  });
  if (stop.aborted) return [];
  plan("completed", "inProgress");
  const question = await ask(
    "item/tool/requestUserInput",
    {
      ...ids,
      itemId: uuid(),
      isBlocking: true,
      autoResolutionMs: null,
      questions: [
        {
          id: "color",
          header: "Color",
          question: "Which color should it be?",
          isOther: true,
          isSecret: false,
          options: [
            { label: "Purple", description: "Like the phone" },
            { label: "Amber", description: "Like the lamp" },
          ],
        },
      ],
    },
    stop,
  );
  plan("completed", "completed");
  return [
    `Command: ${approval?.decision}.`,
    `Color: ${question?.answers?.color?.answers?.join(", ")}.`,
  ];
}

const live = new Map<string, AbortController>();
async function answer(
  t: Thread,
  id: string,
  prompt: string,
  began: number,
  stop: AbortSignal,
) {
  const n = t.turns,
    ids = { threadId: t.id, turnId: id };
  note("thread/status/changed", {
    threadId: t.id,
    status: { type: "active", activeFlags: [] },
  });
  note("turn/started", { threadId: t.id, turn: turn(id, "inProgress", began) });
  const user = {
    type: "userMessage",
    id: uuid(),
    clientId: null,
    content: [{ type: "text", text: prompt, text_elements: [] }],
  };
  note("item/started", { ...ids, item: user, startedAtMs: Date.now() });
  note("item/completed", { ...ids, item: user, completedAtMs: Date.now() });
  const itemId = uuid(),
    agent = (text: string) => ({
      type: "agentMessage",
      id: itemId,
      text,
      phase: "final_answer",
      memoryCitation: null,
      moderation: null,
      delivery: null,
      questions: null,
    });
  const worked = prompt.includes("StudioAsk417")
    ? await work(ids, t.cwd, stop)
    : null;
  note("item/started", { ...ids, item: agent(""), startedAtMs: Date.now() });
  const slow = prompt.includes("SlowStudio906"); // Sent by TestCardRealServer with JESUSD_SLOW=1.
  const draft = journey && /draft a reply to this/i.test(prompt);
  const parts = worked
    ? worked
    : draft
      ? [
          "Thanks for checking, Maya.",
          "Thursday evening works well for me.",
          "I can come by after dinner.",
          "I'll bring my notes, too.",
          "We can compare our favorite chapters.",
          "I'd like to hear what you think.",
          "If your schedule changes, just let me know.",
          "I'm happy to find another time.",
          "Thanks for setting this up.",
          "See you soon!",
        ]
      : journey && /make it shorter/i.test(prompt)
        ? ["Thanks, Maya! Thursday works."]
        : slow
          ? Array.from({ length: 33 }, (_, i) => `LabPulse Studio ${i + 1}.`)
          : n === 1
            ? FIRST
            : n === 2
              ? SECOND
              : later(n);
  let text = "";
  for (const [i, part] of parts.entries()) {
    await Bun.sleep(i === 0 ? STEP : draft ? 11_000 : slow ? SLOW_STEP : STEP);
    if (stop.aborted) break;
    const delta = part + (i < parts.length - 1 ? "\n\n" : "");
    text += delta;
    note("item/agentMessage/delta", { ...ids, itemId, delta });
  }
  const status = stop.aborted ? "interrupted" : "completed";
  note("item/completed", {
    ...ids,
    item: agent(text),
    completedAtMs: Date.now(),
  });
  live.delete(t.id);
  note("thread/status/changed", { threadId: t.id, status: { type: "idle" } });
  note("turn/completed", { threadId: t.id, turn: turn(id, status, began) });
}

for await (const line of createInterface({ input: process.stdin })) {
  let m: any;
  try {
    m = JSON.parse(line);
  } catch {
    continue;
  }
  if (m?.id !== undefined && !m.method) asked.get(m.id)?.(m.result);
  if (!m?.method) continue;
  if (m.id === undefined) continue;
  const reply = (result: unknown) => say({ id: m.id, result });
  const fail = (code: number, message: string) =>
    say({ id: m.id, error: { code, message } });
  const p = m.params ?? {};
  switch (m.method) {
    case "initialize":
      reply({
        userAgent: `codex_cli_rs/${VERSION} (Linux; x86_64) fixture`,
        codexHome: home,
        platformFamily: "unix",
        platformOs: "linux",
      });
      break;
    case "account/read":
      reply({ account: null, userId: null, requiresOpenaiAuth: false });
      break;
    case "model/list":
      reply({
        nextCursor: null,
        data: [MODEL, "studio-vision"].map((model) => ({
          id: model,
          model,
          upgrade: null,
          upgradeInfo: null,
          availabilityNux: null,
          displayName: `Studio fixture (${model})`,
          description: "Fixed test replies",
          modelSpecialty: null,
          hidden: false,
          supportedReasoningEfforts: [
            { reasoningEffort: "low", description: "Fixture" },
            { reasoningEffort: "high", description: "Deep" },
          ],
          defaultReasoningEffort: "low",
          inputModalities: ["text", "image"],
          supportsPersonality: false,
          multiAgentVersion: null,
          additionalSpeedTiers: [],
          serviceTiers: [],
          defaultServiceTier: null,
          availableAccessPrograms: null,
          isDefault: model === MODEL,
        })),
      });
      break;
    case "skills/list":
      reply({ data: [] });
      break;
    case "thread/start": {
      const t = {
        id: uuid(),
        model: p.model ?? MODEL,
        cwd: p.cwd || process.cwd(),
        created: sec(),
        turns: 0,
      };
      save(t);
      reply(opened(t));
      note("thread/started", { thread: view(t) });
      break;
    }
    case "thread/resume":
    case "thread/read": {
      const t = load(p.threadId);
      if (!t) fail(-32600, "no rollout found for thread");
      else reply(m.method === "thread/read" ? { thread: view(t) } : opened(t));
      break;
    }
    case "turn/start": {
      const t = load(p.threadId);
      if (!t) {
        fail(-32600, "thread not found");
        break;
      }
      // Reject a missing override even when the thread's stored selection looks right.
      if (t.model === "studio-vision" && p.effort !== "high") {
        fail(-32600, "missing selected effort");
        break;
      }
      if (live.has(t.id)) {
        fail(-32600, "a turn is already running");
        break;
      }
      receipt(p);
      const stop = new AbortController(),
        id = uuid(),
        began = Date.now();
      live.set(t.id, stop);
      t.turns++;
      save(t);
      reply({ turn: turn(id, "inProgress", began) });
      const input = p.input ?? [];
      const prompt = input
        .filter((i: any) => i.type === "text")
        .map((i: any) => i.text)
        .join("");
      if (journey) {
        const seen = {
          thread: t.id,
          turn: t.turns,
          draft: /draft a reply to this/i.test(prompt),
          shorter: /make it shorter/i.test(prompt),
          app: /Draft Box/i.test(prompt),
          image: input.some(
            (i: any) => i.type === "image" || i.type === "localImage",
          ),
        };
        appendFileSync(dir + "/turns.jsonl", JSON.stringify(seen) + "\n", {
          mode: 0o600,
        });
      }
      void answer(t, id, prompt, began, stop.signal);
      break;
    }
    case "turn/interrupt":
      live.get(p.threadId)?.abort();
      reply({});
      break;
    case "thread/unsubscribe":
      reply({ status: "unsubscribed" });
      break;
    default:
      fail(-32601, `fixture does not implement ${m.method}`);
  }
}
process.exit(0);
