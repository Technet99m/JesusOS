import { afterAll, beforeEach, expect, test } from "bun:test";
import {
  existsSync,
  mkdtempSync,
  readFileSync,
  rmdirSync,
  unlinkSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import {
  answer,
  blocks,
  checkInit,
  requestFrom,
  requestId,
  restrictions,
} from "./ask-model";

const id = "f1a7c80c-5c38-4200-b3a7-57f600bc32a2";
const failure = "Restricted Claude session failed at ";

function chunk(type: string, data = Buffer.alloc(0)) {
  const size = Buffer.alloc(4);
  size.writeUInt32BE(data.length);
  return Buffer.concat([size, Buffer.from(type), data, Buffer.alloc(4)]);
}
function png(width = 2, types = ["IDAT", "IEND"], extra = "") {
  const header = Buffer.alloc(13);
  header.writeUInt32BE(width, 0);
  header.writeUInt32BE(2, 4);
  return Buffer.concat([
    Buffer.from("89504e470d0a1a0a", "hex"),
    chunk("IHDR", header),
    ...types.map((type) => chunk(type, Buffer.alloc(type === "IEND" ? 0 : 8))),
    Buffer.from(extra),
  ]).toString("base64");
}
const request = {
  id,
  source: "Parcel Inbox",
  question: "PRIVATE-QUESTION",
  previousQuestion: "",
  previousAnswer: "",
  png: png(),
};
const init = {
  type: "system",
  subtype: "init",
  session_id: "s1",
  claude_code_version: "2.1.358",
  model: "claude-sonnet-5-6",
  permissionMode: "dontAsk",
  apiKeySource: "none",
  analytics_disabled: true,
  served_by_anthropic: true,
  tools: [],
  mcp_servers: [],
  skills: [],
  slash_commands: [],
  additional_directories: [],
  plugins: [{ path: "builtin" }],
};
const result = {
  type: "result",
  subtype: "success",
  session_id: "s1",
  is_error: false,
  permission_denials: [],
  stop_reason: "end_turn",
  num_turns: 1,
  result: "READY",
};
const says = (...content: unknown[]) => ({
  type: "assistant",
  message: { content },
});
const signedIn = {
  loggedIn: true,
  authMethod: "claude.ai",
  apiProvider: "firstParty",
  subscriptionType: "max",
};

test("accepts only a complete reviewed request", () => {
  expect(requestFrom(JSON.stringify(request))).toEqual(request);
  const followup = { previousQuestion: "Before?", previousAnswer: "Yes" };
  expect(requestFrom(JSON.stringify({ ...request, ...followup }))).toEqual({
    ...request,
    ...followup,
  });
  for (const change of [
    { id: "../" + id },
    { id: [id] },
    { extra: 1 },
    { source: "x".repeat(301) },
    { question: " " },
    { question: "x".repeat(1501) },
    { question: "a\u0000b" },
    { question: "\ud800" },
    { previousQuestion: "Before?" },
    { previousAnswer: "Yes" },
    { previousQuestion: "Before?", previousAnswer: "x".repeat(8001) },
    { png: 1 },
    { png: request.png + "\n" },
    { png: Buffer.from("x".repeat(100)).toString("base64") },
    { png: png(0) },
    { png: png(1281) },
    { png: png(2, ["IEND"]) },
    { png: png(2, ["IDAT"]) },
    { png: png(2, ["tEXt", "IDAT", "IEND"]) },
    { png: png(2, ["IDAT", "IEND"], "trailing") },
  ])
    expect(() =>
      requestFrom(JSON.stringify({ ...request, ...change })),
    ).toThrow(/model input or response$/);
  const { source: _, ...missing } = request;
  for (const data of ["", "{", "null", "[]", "1", JSON.stringify(missing)])
    expect(() => requestFrom(data)).toThrow(/model input or response$/);
});

test("extracts only a valid identifier from an otherwise invalid request", () => {
  expect(requestId(JSON.stringify({ id, png: 1 }))).toBe(id);
  for (const value of [
    undefined,
    null,
    1,
    [id],
    id.toUpperCase(),
    id + "\n",
    " " + id,
    id + "';id",
  ])
    expect(() => requestId(JSON.stringify({ id: value }))).toThrow(
      "Rejected model input or response",
    );
  for (const data of ["", "{PRIVATE", "null", "[]", '"' + id + '"'])
    expect(() => requestId(data)).toThrow(
      /^(Rejected|Malformed) model input or response$/,
    );
  expect(() => requestId(" ".repeat(10 * 1024 * 1024 + 1))).toThrow("Rejected");
});

const badInit: Record<string, unknown>[] = [
  { subtype: "status" },
  { claude_code_version: "2.1.359" },
  { model: "claude-opus-5-6" },
  { permissionMode: "default" },
  { apiKeySource: "ANTHROPIC_API_KEY" },
  { analytics_disabled: false },
  { served_by_anthropic: undefined },
  ...[
    "tools",
    "mcp_servers",
    "skills",
    "slash_commands",
    "additional_directories",
  ].flatMap((key) => [
    { [key]: ["Bash"] },
    { [key]: undefined },
    { [key]: "" },
  ]),
  { plugins: undefined },
  { plugins: [null] },
  { plugins: [{ path: "builtin" }, { path: "/tmp/plugin" }] },
];
test("requires every restriction in the session's own report", () => {
  checkInit(init);
  checkInit({ ...init, plugins: [] });
  for (const change of badInit)
    expect(() => checkInit({ ...init, ...change })).toThrow(
      "Rejected model input or response",
    );
});

// A local program speaking the CLI protocol. It has no provider or network.
const home = mkdtempSync(join(tmpdir(), "fake-claude-"));
const file = (name: string) => join(home, name);
writeFileSync(
  file("claude"),
  `#!${process.execPath}
import {appendFileSync,mkdirSync,readFileSync,writeFileSync} from "node:fs";
import {createInterface} from "node:readline";
const home=process.env.HOME,args=process.argv.slice(2);
const plan=JSON.parse(readFileSync(home+"/plan.json","utf8"));
const log=e=>appendFileSync(home+"/log",JSON.stringify(e)+"\\n");
log({args,env:Object.keys(process.env),cwd:process.cwd(),tmp:process.env.TMPDIR});
if(args[0]==="auth"){console.log(JSON.stringify(plan.auth));process.exit(plan.authCode)}
mkdirSync(process.env.TMPDIR+"/claude-"+process.getuid());
if(plan.stray)writeFileSync(process.env.TMPDIR+"/stray","keep");
let turn=0;
for await(const line of createInterface({input:process.stdin})){
 log({input:JSON.parse(line)});
 for(const e of plan.turns[turn++]??[])console.log(typeof e==="string"?e:JSON.stringify(e));
 if(plan.exitAfter===turn)process.exit(plan.code);
}
process.exit(plan.code);
`,
  { mode: 0o700 },
);
const saved = { HOME: process.env.HOME, PATH: process.env.PATH };
const env = { HOME: home, PATH: home + ":" + saved.PATH };
beforeEach(() => {
  writeFileSync(file("log"), "");
});
afterAll(() => {
  for (const name of ["claude", "plan.json", "log"]) unlinkSync(file(name));
  rmdirSync(home);
});

function plan(change: Record<string, unknown> = {}) {
  writeFileSync(
    file("plan.json"),
    JSON.stringify({
      auth: signedIn,
      authCode: 0,
      code: 0,
      turns: [
        [init, { type: "rate_limit_event" }, says({ type: "text" }), result],
        [init, says({ type: "thinking" }), { ...result, result: " Answer " }],
      ],
      ...change,
    }),
  );
}
type Entry = {
  args?: string[];
  env?: string[];
  cwd?: string;
  tmp?: string;
  input?: { message: { content: unknown[] } };
};
const entries = (): Entry[] =>
  readFileSync(file("log"), "utf8")
    .split("\n")
    .filter(Boolean)
    .map((line) => JSON.parse(line));
const inputs = () =>
  entries().flatMap((e) => (e.input ? [e.input.message.content] : []));
async function ask(beforeSend?: () => Promise<void>) {
  Object.assign(process.env, env);
  try {
    return await answer(requestFrom(JSON.stringify(request)), beforeSend);
  } finally {
    Object.assign(process.env, saved);
  }
}

test("sends approved data once, after the capability and approval checks", async () => {
  plan();
  let checks = 0;
  const reply = await ask(async () => {
    checks++;
    expect(inputs()).toHaveLength(1);
    expect(readFileSync(file("log"), "utf8")).not.toContain("PRIVATE");
  });
  expect(reply).toBe("Answer");
  expect(checks).toBe(1);
  expect(inputs()).toEqual([
    [{ type: "text", text: "Local connection check. Reply only READY." }],
    blocks(request),
  ]);
  const [auth, session] = entries();
  expect(auth.args).toEqual(["auth", "status", "--json"]);
  expect(session.args!.slice(-restrictions.length)).toEqual([...restrictions]);
  expect(session.args!.join()).not.toContain("PRIVATE");
  expect(restrictions.at(-1)).toContain("fewer than 8000 characters");
  for (const name of session.env!)
    expect([
      "HOME",
      "PATH",
      "TMPDIR",
      "CLAUDE_CODE_DISABLE_NONESSENTIAL_TRAFFIC",
      "DISABLE_AUTOUPDATER",
    ]).toContain(name);
  expect(session.cwd).toBe(session.tmp);
  expect(existsSync(session.tmp!)).toBe(false);
  expect(await ask()).toBe("Answer");
});

test("rejects other sign-ins before starting a session", async () => {
  for (const change of [
    { auth: null },
    { auth: { ...signedIn, loggedIn: false } },
    { auth: { ...signedIn, apiProvider: "bedrock" } },
    { auth: { ...signedIn, subscriptionType: "pro" } },
    { authCode: 1 },
  ]) {
    writeFileSync(file("log"), "");
    plan(change);
    await expect(ask()).rejects.toThrow(failure + "sign-in");
    expect(entries()).toHaveLength(1);
  }
});

test("sends nothing when the connection check is not clean", async () => {
  for (const turn of [
    [{ ...init, tools: ["Bash"] }, result],
    [{ ...init, session_id: undefined }, result],
    [init, { ...init, session_id: "s2" }, result],
    [result],
    [init, says({ type: "tool_use", name: "Bash" }), result],
    [init, says({ type: "PRIVATE" }), result],
    [init, { type: "assistant" }, result],
    [init, { type: "user" }, result],
    [init, { type: "control_request" }, result],
    [init, "{PRIVATE", result],
    [init, "null", result],
    [init, { ...result, session_id: "s2" }],
    [init, { ...result, result: "Hello" }],
    [init, { ...result, num_turns: 2 }],
    [init, { ...result, permission_denials: [{}] }],
    [init, { ...result, permission_denials: undefined }],
    [init, { ...result, is_error: true }],
  ]) {
    writeFileSync(file("log"), "");
    plan({ turns: [turn] });
    let checks = 0;
    const error = await ask(async () => {
      checks++;
    }).catch((e) => e);
    expect(error.message).toBe(failure + "connection check");
    expect(error.cause).toBeUndefined();
    expect(checks).toBe(0);
    expect(inputs()).toHaveLength(1);
  }
});

test("sends nothing when the approval check rejects or the session ends", async () => {
  plan();
  const error = await ask(async () => {
    throw Error("PRIVATE");
  }).catch((e) => e);
  expect(error.message).toBe(failure + "approval check");
  expect(error.cause).toBeUndefined();
  expect(inputs()).toHaveLength(1);
  writeFileSync(file("log"), "");
  plan({ exitAfter: 1 });
  await expect(ask(() => new Promise(() => {}))).rejects.toThrow(
    failure + "approval check",
  );
  expect(inputs()).toHaveLength(1);
});

test("rejects an unclean answer", async () => {
  const good = { ...result, result: "Answer" };
  for (const change of [
    {
      turns: [
        [init, result],
        [says({ type: "tool_use" }), good],
      ],
    },
    {
      turns: [
        [init, result],
        [{ ...init, tools: ["Bash"] }, good],
      ],
    },
    { turns: [[init, result], [{ ...good, result: "x".repeat(8001) }]] },
    { turns: [[init, result], [{ ...good, result: " " }]] },
    {
      turns: [
        [init, result],
        [good, good],
      ],
    },
    { turns: [[init, result], []] },
    { code: 1 },
  ]) {
    plan(change);
    await expect(ask()).rejects.toThrow(failure + "answer");
  }
});

test("removes only the known empty temporary directories", async () => {
  plan({ stray: true });
  expect(await ask()).toBe("Answer");
  const dir = entries()[0].tmp!;
  expect(readFileSync(join(dir, "stray"), "utf8")).toBe("keep");
  expect(existsSync(join(dir, "claude-" + process.getuid!()))).toBe(false);
  unlinkSync(join(dir, "stray"));
  rmdirSync(dir);
});

test("sends nothing after cancellation", async () => {
  plan();
  // Cancellation is permanent, so signal a separate process, never this one.
  const child = Bun.spawn(
    [
      process.execPath,
      "-e",
      `import {answer} from ${JSON.stringify(join(import.meta.dir, "ask-model.ts"))};
await answer(${JSON.stringify(request)},async()=>{process.kill(process.pid,"SIGTERM")}).then(()=>console.log("sent"),e=>console.log(e.message));`,
    ],
    { env: { ...process.env, ...env }, stdout: "pipe", stderr: "pipe" },
  );
  const [output] = await Promise.all([
    new Response(child.stdout).text(),
    new Response(child.stderr).text(),
    child.exited,
  ]);
  expect(output.trim()).toBe(failure + "cancelled");
  expect(inputs()).toHaveLength(1);
  expect(existsSync(entries()[0].tmp!)).toBe(false);
});
