import { afterEach, expect, test } from "bun:test";
import {
  chmodSync,
  existsSync,
  linkSync,
  mkdirSync,
  mkdtempSync,
  realpathSync,
  symlinkSync,
  writeFileSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import type { CliResult } from "./live-t3-cli";
import { reserveLab } from "./live-t3-lab";

const environment = "11111111-2222-4333-8444-555555555555";
const project = "mcp:66666666-7777-4888-8999-aaaaaaaaaaaa";
const anchor = "mcp:launch:abc123";
const web = `https://app.t3.codes/threads/${environment}/mcp%3Alaunch%3Aabc123`;
const secret = "private-value";

const names = [
  "JESUSOS_LAB_FILE",
  "JESUSOS_LAB_PROJECT",
  "JESUSOS_LAB_ENVIRONMENT",
] as const;
const saved = names.map((name) => process.env[name]);
afterEach(() => {
  names.forEach((name, i) => {
    if (saved[i] === undefined) delete process.env[name];
    else process.env[name] = saved[i];
  });
});

// TMPDIR must be outside every git checkout. Scratch directories are kept.
function lab(change: { project?: object; [key: string]: unknown } = {}) {
  const dir = realpathSync(mkdtempSync(join(tmpdir(), "live-t3-lab-")));
  const workspace = join(dir, "workspace");
  mkdirSync(workspace, { mode: 0o700 });
  const file = join(dir, "lab.json");
  const { project: fields, ...rest } = change;
  const descriptor = {
    environmentId: environment,
    anchorThreadId: anchor,
    project: {
      id: project,
      title: "JesusOS Lab",
      workspaceRoot: workspace,
      scripts: [],
      deletedAt: null,
      archivedAt: null,
      ...fields,
    },
    ...rest,
  };
  writeFileSync(file, JSON.stringify(descriptor), { mode: 0o600 });
  chmodSync(file, 0o600);
  process.env.JESUSOS_LAB_FILE = file;
  process.env.JESUSOS_LAB_PROJECT = project;
  process.env.JESUSOS_LAB_ENVIRONMENT = environment;
  return { dir, workspace, file, used: file + ".used" };
}

type Step = string | (() => CliResult | Promise<CliResult>);
const shown = (link: string, threadId = anchor) =>
  JSON.stringify({ thread: { threadId, link }, messages: [], error: null });
const good: Step[] = ["render-farm\n", shown(web), "[]\n", "[]"];

function fake(steps: Step[] = good) {
  const left = [...steps];
  const calls: string[][] = [];
  const runner = async (cmd: string[], input: string) => {
    expect(input).toBe("");
    calls.push(cmd);
    const step = left.shift();
    if (step === undefined) throw Error("Unexpected call");
    return typeof step === "function" ? step() : { code: 0, stdout: step };
  };
  return { calls, runner };
}

async function failure(run: Promise<unknown>): Promise<string> {
  try {
    await run;
  } catch (error) {
    return (error as Error).message;
  }
  throw Error("Expected the lab check to fail");
}

async function rejectedBeforeCli(what: string, used: string) {
  const { calls, runner } = fake();
  expect(await failure(reserveLab(project, runner))).toBe(
    "T3 lab check failed: " + what,
  );
  expect(calls).toHaveLength(0);
  expect(existsSync(used)).toBe(false);
}

test("verifies the lab with fixed read-only commands, once", async () => {
  const { workspace, used } = lab();
  const { calls, runner } = fake();
  expect((await reserveLab(project, runner)).environmentId).toBe(environment);
  expect(calls).toEqual([
    ["t3", "environment", "name"],
    ["t3", "thread", "show", anchor, "--messages", "0", "--json"],
    ["t3", "thread", "list", "--project", project, "--json"],
    ["t3", "thread", "list", "--project", workspace, "--json"],
  ]);
  expect(existsSync(used)).toBe(true);
  expect(await failure(reserveLab(project, runner))).toContain("already used");
  expect(calls).toHaveLength(4);
});

test("accepts the exact t3-thread link", async () => {
  lab();
  const link = `t3-thread://v2/${environment}/${anchor}`;
  const { runner } = fake([good[0]!, shown(link), "[]", "[]"]);
  expect((await reserveLab(project, runner)).environmentId).toBe(environment);
});

test("only one of two concurrent runs passes", async () => {
  lab();
  // Both runs finish their last CLI check before either can claim the file.
  const gate = Promise.withResolvers<void>();
  let waiting = 0;
  const last = async () => {
    if (++waiting === 2) gate.resolve();
    await gate.promise;
    return { code: 0, stdout: "[]" };
  };
  const runs = [1, 2].map(() =>
    reserveLab(project, fake([...good.slice(0, 3), last]).runner),
  );
  const results = await Promise.allSettled(runs);
  expect(results.map(({ status }) => status).sort()).toEqual([
    "fulfilled",
    "rejected",
  ]);
});

test("rejects wrong descriptor fields before any CLI call", async () => {
  const cases: [string, Parameters<typeof lab>[0]][] = [
    ["descriptor fields", { extra: secret }],
    ["descriptor fields", { project: { extra: secret } }],
    ["environment ID", { environmentId: project.slice(4) }],
    ["environment ID", { environmentId: secret }],
    ["anchor thread ID", { anchorThreadId: "--json" }],
    ["project ID", { project: { id: "mcp:" + environment } }],
    ["project metadata", { project: { title: "JesusOS Lab " } }],
    ["project metadata", { project: { scripts: [{ name: secret }] } }],
    ["project metadata", { project: { scripts: null } }],
    ["project metadata", { project: { deletedAt: "2026-01-01" } }],
    ["project metadata", { project: { archivedAt: "2026-01-01" } }],
    ["workspace", { project: { workspaceRoot: "workspace" } }],
    ["workspace", { project: { workspaceRoot: "/missing-" + secret } }],
  ];
  for (const [what, change] of cases)
    await rejectedBeforeCli(what, lab(change).used);
});

test("requires matching project and environment variables", async () => {
  let { used } = lab();
  process.env.JESUSOS_LAB_PROJECT = "mcp:" + environment;
  await rejectedBeforeCli("project ID", used);
  ({ used } = lab());
  delete process.env.JESUSOS_LAB_ENVIRONMENT;
  await rejectedBeforeCli("environment ID", used);
  ({ used } = lab());
  delete process.env.JESUSOS_LAB_FILE;
  await rejectedBeforeCli("JESUSOS_LAB_FILE is not set", used);
});

test("requires a private regular descriptor outside the repo", async () => {
  let made = lab();
  for (const mode of [0o644, 0o640, 0o400]) {
    chmodSync(made.file, mode);
    await rejectedBeforeCli("descriptor file", made.used);
  }
  made = lab();
  chmodSync(made.dir, 0o777);
  await rejectedBeforeCli("descriptor file", made.used);
  chmodSync(made.dir, 0o700);

  made = lab();
  linkSync(made.file, join(made.dir, "second.json"));
  await rejectedBeforeCli("descriptor file", made.used);

  made = lab();
  const alias = join(made.dir, "alias.json");
  symlinkSync(made.file, alias);
  for (const path of [
    alias,
    made.workspace,
    "lab.json",
    join(import.meta.dir, "live-t3-lab.ts"),
  ]) {
    process.env.JESUSOS_LAB_FILE = path;
    await rejectedBeforeCli("descriptor file", path + ".used");
  }

  made = lab();
  writeFileSync(made.file, secret);
  await rejectedBeforeCli("descriptor file", made.used);
});

test("requires an empty canonical workspace outside git", async () => {
  let made = lab();
  writeFileSync(join(made.workspace, "file"), "");
  await rejectedBeforeCli("workspace", made.used);

  made = lab();
  mkdirSync(join(made.dir, ".git"));
  await rejectedBeforeCli("workspace", made.used);

  const { workspace, dir } = lab();
  const alias = join(dir, "alias");
  symlinkSync(workspace, alias);
  for (const workspaceRoot of [alias, workspace + "/"])
    await rejectedBeforeCli(
      "workspace",
      lab({ project: { workspaceRoot } }).used,
    );
});

test("CLI failures stop the run, stay private and keep the file", async () => {
  const bad: Step[][] = [
    [
      secret,
      "render-farm-2",
      () => ({ code: 1, stdout: "render-farm" }),
      () => {
        throw Error(secret);
      },
    ],
    [
      secret,
      "null",
      "{}",
      shown(web, "other"),
      shown(web + "-other"),
      shown(`[t](${web})`),
      shown(web.replace(environment, project.slice(4))),
      shown(web.replace("app.t3.codes", "other.invalid")),
      () => ({ code: 1, stdout: shown(web) }),
    ],
    [secret, "", "{}", "null", `[{"title":"${secret}"}]`],
    [secret, "", "{}", "null", `[{"title":"${secret}"}]`],
  ];
  for (const [index, steps] of bad.entries())
    for (const step of steps) {
      const { used } = lab();
      const { calls, runner } = fake([...good.slice(0, index), step]);
      const message = await failure(reserveLab(project, runner));
      expect(message).toMatch(
        /^T3 lab check failed: (environment name|anchor thread|unused project)$/,
      );
      expect(calls).toHaveLength(index + 1);
      expect(existsSync(used)).toBe(false);
    }
});

test("rechecks the workspace after the CLI calls", async () => {
  const { workspace, used } = lab();
  const { runner } = fake([
    ...good.slice(0, 3),
    () => {
      writeFileSync(join(workspace, "file"), "");
      return { code: 0, stdout: "[]" };
    },
  ]);
  expect(await failure(reserveLab(project, runner))).toContain("workspace");
  expect(existsSync(used)).toBe(false);
});
