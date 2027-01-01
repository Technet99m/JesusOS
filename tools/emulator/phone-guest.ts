import { join } from "node:path";
import { checkLineageShell } from "./identity";

type Command = (
  args: string[],
  ms?: number,
  input?: Uint8Array,
) => Promise<string>;

const controller = "org.jesusos.phoneagent";

// Android never updates a persistent app in place. A built-in controller cannot stand in
// for the test copy either: it refuses the rooted test shell and has no lab provider.
export async function requireNoController(command: Command) {
  const listing = await command([
    "shell",
    "pm list packages -f --user 0 " + controller,
  ]);
  for (const line of listing.split(/\r?\n/)) {
    const path = line.match(/^package:(.+)=org\.jesusos\.phoneagent$/)?.[1];
    if (path)
      throw Error(
        "Phone Use is already installed at " +
          path +
          ", and Android does not replace it. Use a fresh guest with an image without preinstalled Phone Use, staged without JESUSOS_LOCAL",
      );
  }
}

// Setup for an isolated userdebug guest. No task is created or authorised here.
export async function setupPhoneGuest(
  dir: string,
  boot: string,
  command: Command,
) {
  await checkLineageShell(command, boot);
  const shell = (line: string) => command(["shell", line], 12000);
  const app = controller;
  await requireNoController(command);
  const installed = await command(
    ["install", "-r", "-t", "--user", "0", join(dir, "PhoneAgent.apk")],
    60000,
  );
  if (!/^Success$/m.test(installed)) throw Error("Phone agent install failed");
  const listing = await shell("cmd package list packages -U --user 0 " + app);
  const uid = listing.match(
    /^package:org\.jesusos\.phoneagent uid:(1\d{4})$/m,
  )?.[1];
  if (!uid) throw Error("Missing Android phone controller UID");
  const setting = "settings --user 0 ";
  const original = await shell(
    setting + "get secure enabled_accessibility_services",
  );
  const enabled = await shell(setting + "get secure accessibility_enabled");
  if (!["", "null"].includes(original) || !["0", "null"].includes(enabled))
    throw Error("Expected fresh accessibility settings");
  async function restore() {
    await checkLineageShell(command, boot);
    for (const [key, value] of [
      ["enabled_accessibility_services", original],
      ["accessibility_enabled", enabled],
    ]) {
      await shell(
        setting +
          (value === "null"
            ? "delete secure " + key
            : "put secure " + key + " '" + value + "'"),
      );
    }
  }
  try {
    await shell(
      setting +
        "put secure enabled_accessibility_services " +
        app +
        "/.AgentService",
    );
    await shell(setting + "put secure accessibility_enabled 1");
    await Bun.sleep(2000);
    return { uid, restore };
  } catch (e) {
    await restore();
    throw e;
  }
}

export const phoneStatusInput = Buffer.from(
  [
    {
      jsonrpc: "2.0",
      id: 1,
      method: "initialize",
      params: {
        protocolVersion: "2025-06-18",
        capabilities: {},
        clientInfo: { name: "guest-check", version: "1" },
      },
    },
    { jsonrpc: "2.0", method: "notifications/initialized" },
    {
      jsonrpc: "2.0",
      id: 2,
      method: "tools/call",
      params: { name: "phone_status", arguments: {} },
    },
  ]
    .map((x) => JSON.stringify(x) + "\n")
    .join(""),
);

export function phoneStatusResult(stdout: string) {
  try {
    const messages = stdout
      .trim()
      .split(/\r?\n/)
      .map((s) => JSON.parse(s));
    const result = messages.find((m) => m.id === 2)?.result;
    if (
      messages.some((m) => m.id === 1 && m.result?.serverInfo) &&
      !result?.isError
    ) {
      const state = JSON.parse(result.content[0].text).state;
      if (state === "idle" || state === "disabled") return state;
    }
  } catch {}
  throw Error("Unexpected phone_status response");
}
