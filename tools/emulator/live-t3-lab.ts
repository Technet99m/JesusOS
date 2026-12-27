// Preflight for the live T3 lab. The CLI (0.1.18) cannot read project metadata,
// so the operator pins it from t3_project_read in a private, single-use file.
// Errors carry fixed text only: paths and CLI output may be private.

import {
  closeSync,
  constants,
  fstatSync,
  lstatSync,
  openSync,
  readdirSync,
  readFileSync,
  realpathSync,
} from "node:fs";
import { dirname, isAbsolute, join, relative } from "node:path";
import { runCli, type CliRunner } from "./live-t3-cli";

const uuid = "[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}";
const environmentPattern = new RegExp(`^${uuid}$`);
const projectPattern = new RegExp(`^mcp:${uuid}$`);
const threadPattern = /^[A-Za-z0-9][A-Za-z0-9._:-]{0,199}$/;
const repo = realpathSync(join(import.meta.dir, "../.."));
const timeoutMs = 30_000;

type Lab = { environmentId: string; anchorThreadId: string; workspace: string };

function check(ok: unknown, what: string): asserts ok {
  if (!ok) throw Error("T3 lab check failed: " + what);
}

// Runs one step and replaces any error it raises with fixed text.
function attempt<T>(what: string, step: () => T): T {
  try {
    return step();
  } catch {
    throw Error("T3 lab check failed: " + what);
  }
}

function exactKeys(
  value: unknown,
  keys: string,
): value is Record<string, unknown> {
  return (
    typeof value === "object" &&
    value !== null &&
    !Array.isArray(value) &&
    Object.keys(value).sort().join() === keys
  );
}

function exists(path: string) {
  return lstatSync(path, { throwIfNoEntry: false }) !== undefined;
}

function readDescriptor(file: string): unknown {
  return attempt("descriptor file", () => {
    const inside = relative(repo, file);
    check(
      isAbsolute(file) &&
        realpathSync(file) === file &&
        (inside === ".." || inside.startsWith("../")),
      "location",
    );
    // Others must not be able to swap the file or remove its .used marker.
    const parent = lstatSync(dirname(file));
    check(
      parent.uid === process.getuid!() && (parent.mode & 0o022) === 0,
      "directory",
    );
    const fd = openSync(
      file,
      constants.O_RDONLY | constants.O_NOFOLLOW | constants.O_NONBLOCK,
    );
    try {
      const stat = fstatSync(fd);
      check(
        stat.isFile() &&
          stat.uid === process.getuid!() &&
          (stat.mode & 0o7777) === 0o600 &&
          stat.nlink === 1 &&
          stat.size <= 16_384,
        "mode",
      );
      return JSON.parse(readFileSync(fd, "utf8"));
    } finally {
      closeSync(fd);
    }
  });
}

function parseLab(value: unknown, project: string): Lab {
  check(
    exactKeys(value, "anchorThreadId,environmentId,project") &&
      exactKeys(
        value.project,
        "archivedAt,deletedAt,id,scripts,title,workspaceRoot",
      ),
    "descriptor fields",
  );
  const { environmentId, anchorThreadId } = value;
  const pinned = value.project;
  check(
    typeof environmentId === "string" &&
      environmentPattern.test(environmentId) &&
      environmentId === process.env.JESUSOS_LAB_ENVIRONMENT,
    "environment ID",
  );
  check(
    typeof anchorThreadId === "string" && threadPattern.test(anchorThreadId),
    "anchor thread ID",
  );
  check(
    projectPattern.test(project) &&
      pinned.id === project &&
      project === process.env.JESUSOS_LAB_PROJECT,
    "project ID",
  );
  check(
    pinned.title === "JesusOS Lab" &&
      Array.isArray(pinned.scripts) &&
      pinned.scripts.length === 0 &&
      pinned.deletedAt === null &&
      pinned.archivedAt === null &&
      typeof pinned.workspaceRoot === "string",
    "project metadata",
  );
  return { environmentId, anchorThreadId, workspace: pinned.workspaceRoot };
}

function checkWorkspace(path: string) {
  attempt("workspace", () => {
    check(isAbsolute(path) && realpathSync(path) === path, "canonical");
    const stat = lstatSync(path);
    check(
      stat.uid === process.getuid!() && (stat.mode & 0o7777) === 0o700,
      "workspace mode",
    );
    check(readdirSync(path).length === 0, "empty");
    for (let dir = path; ; dir = dirname(dir)) {
      check(!exists(join(dir, ".git")), "git");
      if (dir === dirname(dir)) break;
    }
  });
}

// Resolves to the verified environment ID and consumes the descriptor. Call it
// right before the launch: every later run needs a new descriptor file.
export async function reserveLab(
  project: string,
  runner: CliRunner = runCli,
): Promise<Lab> {
  const file = process.env.JESUSOS_LAB_FILE;
  check(file, "JESUSOS_LAB_FILE is not set");
  const lab = parseLab(readDescriptor(file), project);
  const used = file + ".used";
  check(!exists(used), "descriptor already used");
  checkWorkspace(lab.workspace);

  async function t3(what: string, ...args: string[]) {
    let result;
    try {
      result = await runner(["t3", ...args], "", timeoutMs);
    } catch {
      throw Error("T3 lab check failed: " + what);
    }
    check(result.code === 0, what);
    return result.stdout;
  }

  const name = await t3("environment name", "environment", "name");
  check(name.trim() === "render-farm", "environment name");

  const anchor = lab.anchorThreadId;
  const shown = await t3(
    "anchor thread",
    "thread",
    "show",
    anchor,
    "--messages",
    "0",
    "--json",
  );
  const thread = attempt("anchor thread", () => JSON.parse(shown).thread);
  // The link is the only CLI output that names the environment ID.
  check(
    thread?.threadId === anchor &&
      [
        `https://app.t3.codes/threads/${lab.environmentId}/${encodeURIComponent(anchor)}`,
        `t3-thread://v2/${lab.environmentId}/${anchor}`,
      ].includes(thread.link),
    "anchor thread",
  );

  for (const target of [project, lab.workspace]) {
    const listed = await t3(
      "unused project",
      "thread",
      "list",
      "--project",
      target,
      "--json",
    );
    const threads = attempt("unused project", () => JSON.parse(listed));
    check(Array.isArray(threads) && threads.length === 0, "unused project");
  }

  checkWorkspace(lab.workspace);
  // Exclusive creation lets exactly one of several concurrent runs through.
  attempt("descriptor already used", () =>
    closeSync(openSync(used, "wx", 0o600)),
  );
  return lab;
}
