import {
  existsSync,
  mkdirSync,
  mkdtempSync,
  realpathSync,
  writeFileSync,
} from "node:fs";
import { basename, join, relative, resolve } from "node:path";
import { networkInterfaces } from "node:os";
import { parseArgs } from "node:util";
import {
  AdbFailure,
  imageInfo,
  log,
  phone,
  product,
  removeAuth,
  requireFree,
  service,
  startBridge,
  spawn,
  tail,
} from "./host";

import { sha256, verifyImages } from "./identity";

function config() {
  const { values: v } = parseArgs({
    args: Bun.argv.slice(2),
    options: {
      kind: { type: "string" },
      out: { type: "string" },
      image: { type: "string" },
      checksums: { type: "string" },
      timeout: { type: "string", default: "300" },
      port: { type: "string", default: "5580" },
      boots: { type: "string", default: "2" },
      provision: { type: "boolean", default: false },
      "restore-snapshot": { type: "boolean", default: false },
      snapshot: { type: "boolean", default: false },
      fixtures: { type: "string" },
      panel: { type: "string" },
      interrupt: { type: "string" },
      "profile-users": { type: "string" },
      power: { type: "boolean", default: false },
      linked: { type: "string" },
      "selection-menu": { type: "string" },
      "jelly-selection": { type: "string" },
      "live-t3": { type: "string" },
      "lock-task": { type: "string" },
      "camera-ask": { type: "boolean" },
      "phone-runtime": { type: "boolean" },
      "this-phone": { type: "boolean" },
      "restart-runtime": { type: "string" },
      "local-agent": { type: "string" },
      "agent-mode": { type: "boolean", default: false },
      "phone-agent": { type: "string" },
      "ask-screen": { type: "boolean", default: false },
      "photo-picker": { type: "boolean", default: false },
      "visual-t3": { type: "boolean", default: false },
      "manual-t3": { type: "boolean", default: false },
      "wg-manager": { type: "string" },
      wireguard: { type: "string" },
      "wg-users": { type: "boolean", default: false },
      "debug-settings": { type: "string" },
      "phone-use": { type: "string" },
      "assist-role": { type: "boolean" },
    },
  });
  const port = Number(v.port),
    timeout = Number(v.timeout),
    boots = Number(v.boots);
  if (
    ![1, 2].includes(boots) ||
    !Number.isInteger(timeout) ||
    timeout < 1 ||
    timeout > 1800 ||
    !Number.isInteger(port) ||
    port % 2 ||
    port < 5554 ||
    port > 5682
  )
    throw Error(
      "Use --boots 1 or 2, --timeout 1..1800 seconds, --port even 5554..5682",
    );
  const source = v.kind === "stock" ? v.image : process.env.ANDROID_PRODUCT_OUT;
  if (!v.kind || !v.out || !source || (v.kind === "lineage" && v.image))
    throw Error(
      "Use --out DIR with --kind stock --image SDK_IMAGE_DIR or --kind lineage with ANDROID_PRODUCT_OUT set",
    );
  const image = imageInfo(v.kind, source);
  // Each of these tests must start with an untouched, single-user guest.
  const dedicatedBoot =
    image.kind === "lineage" &&
    boots === 1 &&
    v.provision &&
    !!v.checksums &&
    !v.snapshot &&
    !v["restore-snapshot"] &&
    !v.power &&
    !v["assist-role"] &&
    [
      v.panel,
      v.fixtures,
      v.linked,
      v["phone-use"],
      v["selection-menu"],
      v["wg-manager"],
    ].every((option) => option === undefined);
  const isolated = ["interrupt", "profile-users", "jelly-selection"] as const;
  const selected = isolated.filter((flag) => v[flag] !== undefined);
  if (
    v["wg-users"] &&
    (!dedicatedBoot ||
      !v.wireguard ||
      !v["debug-settings"] ||
      selected.length !== 0)
  )
    throw Error(
      "Use --wg-users with --wireguard DIR and --debug-settings DIR alone on a single checksummed, provisioned Lineage boot",
    );
  function isolatedSuite(flag: (typeof isolated)[number], apk: string) {
    if (v[flag] === undefined) return;
    const dir = v[flag] && realpathSync(v[flag]);
    if (
      !dir ||
      !dedicatedBoot ||
      v.wireguard !== undefined ||
      v["debug-settings"] !== undefined ||
      selected.length !== 1 ||
      !existsSync(join(dir, apk))
    )
      throw Error(
        "Use --" +
          flag +
          " DIR with " +
          apk +
          " alone on a single checksummed, provisioned Lineage boot",
      );
    return dir;
  }
  const interrupt = isolatedSuite("interrupt", "PanelTests.apk");
  const profileUsers = isolatedSuite("profile-users", "ProfileTests.apk");
  const jellySelection = isolatedSuite(
    "jelly-selection",
    "JellySelectionTests.apk",
  );
  const liveT3 = v["live-t3"];
  const picker = v["photo-picker"];
  if (picker && (!jellySelection || liveT3 !== undefined))
    throw Error(
      "Use --photo-picker with --jelly-selection DIR and no live T3 connection",
    );
  const localThreads = v["this-phone"];
  if (
    localThreads &&
    (!jellySelection ||
      picker ||
      v["ask-screen"] ||
      v["agent-mode"] ||
      v["local-agent"] !== undefined ||
      v["phone-agent"] !== undefined ||
      liveT3 !== undefined ||
      v["manual-t3"] ||
      v["visual-t3"])
  )
    throw Error("Use --this-phone with a dedicated --jelly-selection DIR");
  const restartRuntime = v["restart-runtime"];
  if (
    restartRuntime !== undefined &&
    (!localThreads ||
      !restartRuntime ||
      !existsSync(join(restartRuntime, "DebugSettingsTests.apk")))
  )
    throw Error(
      "Use --restart-runtime DIR with --this-phone and the debug settings test kit",
    );
  const localAgent = v["local-agent"];
  if (
    localAgent !== undefined &&
    (!localAgent ||
      !dedicatedBoot ||
      selected.length ||
      v.wireguard ||
      v["debug-settings"] ||
      v["ask-screen"] ||
      v["agent-mode"] ||
      liveT3 ||
      picker ||
      v["manual-t3"] ||
      v["visual-t3"] ||
      !existsSync(join(localAgent, "enter")))
  )
    throw Error(
      "Use --local-agent DIR on one dedicated checksummed Lineage boot",
    );
  const agent = v["phone-agent"];
  if (agent !== undefined) {
    if (
      !jellySelection ||
      ![
        "semantic",
        "visual",
        "calculator",
        "theme",
        "offline",
        "parcel",
      ].includes(agent) ||
      v["ask-screen"] ||
      v["agent-mode"]
    )
      throw Error(
        "Use --phone-agent semantic|visual|calculator|theme|offline|parcel with --jelly-selection DIR",
      );
    const files =
      agent === "offline" || agent === "parcel"
        ? [
            "PhoneAgent.apk",
            "DebugSettingsTests.apk",
            "phone-mcp",
            "phone-probe",
            "static-check",
          ]
        : ["PhoneAgentLab.apk"];
    files.push(
      "PhoneAgentTests.apk",
      ...(agent === "parcel"
        ? ["failing.apk", "fixed.apk"]
        : agent === "calculator" || agent === "theme"
          ? []
          : ["PhonePractice.apk"]),
    );
    for (const file of files)
      if (!existsSync(join(jellySelection, file)))
        throw Error("Missing Phone Use fixture " + file);
  }
  const ask = v["ask-screen"] || !!agent;
  const fast = v["agent-mode"];
  const lockTask = v["lock-task"];
  const cameraAsk = v["camera-ask"];
  const phoneRuntime = v["phone-runtime"];
  const feature = lockTask !== undefined || cameraAsk || phoneRuntime;
  if (
    feature &&
    ((phoneRuntime && (lockTask !== undefined || cameraAsk)) ||
      !dedicatedBoot ||
      !jellySelection ||
      picker ||
      ask ||
      fast ||
      localThreads ||
      localAgent !== undefined ||
      liveT3 !== undefined ||
      v.wireguard !== undefined ||
      v["debug-settings"] !== undefined ||
      v["manual-t3"] ||
      v["visual-t3"] ||
      (lockTask !== undefined &&
        (cameraAsk ||
          !lockTask ||
          !["PhoneAgentLab.apk", "PhoneAgentTests.apk"].every((name) =>
            existsSync(join(lockTask, name)),
          ))))
  )
    throw Error(
      "Use one of --lock-task DIR, --phone-runtime or --camera-ask with a dedicated provisioned checksummed Lineage boot and --jelly-selection DIR",
    );
  if (fast && (!ask || !jellySelection))
    throw Error("Use --agent-mode with --ask-screen and --jelly-selection DIR");
  if (
    ask &&
    (!dedicatedBoot ||
      v.wireguard !== undefined ||
      v["debug-settings"] !== undefined ||
      v["manual-t3"] ||
      v["visual-t3"] ||
      liveT3 !== undefined ||
      picker ||
      (!jellySelection &&
        (selected.length ||
          !/^:[0-9]+(?:[.][0-9]+)?$/.test(process.env.DISPLAY ?? ""))))
  )
    throw Error(
      "Use --ask-screen on a clean provisioned checksummed phone with --jelly-selection DIR or a local display",
    );
  const manual = v["manual-t3"] || (ask && !jellySelection);
  const visual = v["visual-t3"];
  if ((v["manual-t3"] || visual) && !liveT3)
    throw Error("These options require --live-t3");
  if (
    manual &&
    (!dedicatedBoot ||
      selected.length ||
      v.wireguard !== undefined ||
      v["debug-settings"] !== undefined ||
      !/^:[0-9]+(?:[.][0-9]+)?$/.test(process.env.DISPLAY ?? ""))
  )
    throw Error(
      "Manual T3 needs an isolated local X display and one clean checksummed, provisioned Lineage boot without test suites",
    );
  if (
    liveT3 !== undefined &&
    ((!jellySelection && !manual) ||
      process.env.JESUSOS_LAB_PROJECT !== liveT3 ||
      !/^mcp:[0-9a-f-]{36}$/.test(liveT3))
  )
    throw Error(
      "Use --live-t3 PROJECT_ID with an isolated Jelly test or --manual-t3",
    );
  if (v.checksums && image.kind !== "lineage")
    throw Error("--checksums requires a Lineage image");
  const fixtures = v.fixtures && realpathSync(v.fixtures);
  if (v.power && !v.panel) throw Error("--power requires --panel DIR");
  if (v.panel && v["assist-role"])
    throw Error("Use --panel or --assist-role separately");
  if (v.panel)
    for (const name of image.kind === "stock"
      ? ["JesusAssistant.apk", "PanelTests.apk"]
      : ["PanelTests.apk"])
      if (!existsSync(join(v.panel, name)))
        throw Error("Incomplete panel tests directory");
  if (v["assist-role"] && !fixtures)
    throw Error("--assist-role requires --fixtures DIR");
  const phoneUse = v["phone-use"] && realpathSync(v["phone-use"]);
  if (phoneUse && fixtures && phoneUse !== fixtures)
    throw Error(
      "Use the same private directory for --fixtures and --phone-use",
    );
  if (phoneUse)
    for (const name of ["TestTarget", "PhoneUse", "PhoneUseTests"])
      if (!existsSync(join(phoneUse, name + ".apk")))
        throw Error("Incomplete Phone Use directory");
  const linked = v.linked && realpathSync(v.linked);
  if (linked && !existsSync(join(linked, "LinkedTests.apk")))
    throw Error("Missing linked fixture APK");
  const manager = v["wg-manager"] && realpathSync(v["wg-manager"]);
  if (manager)
    for (const name of ["Manager.apk", "ManagerTests.apk"])
      if (!existsSync(join(manager, name)))
        throw Error("Incomplete manager fixture directory");
  if (v.wireguard && image.kind === "lineage" && !v["debug-settings"])
    throw Error("Lineage --wireguard requires explicit --debug-settings DIR");
  if (v.wireguard)
    for (const name of ["peers", "probe", "ProbeApp.apk", "ProfileTests.apk"])
      if (!existsSync(join(v.wireguard, name)))
        throw Error("Incomplete WireGuard fixture directory");
  const selectionMenu =
    v["selection-menu"] && realpathSync(v["selection-menu"]);
  if (
    v["selection-menu"] !== undefined &&
    (!selectionMenu ||
      image.kind !== "lineage" ||
      !v.provision ||
      !v.checksums ||
      v.wireguard ||
      !existsSync(join(selectionMenu, "SelectionMenuTests.apk")))
  )
    throw Error(
      "Use --selection-menu DIR on checksummed, provisioned Lineage without --wireguard",
    );
  const debugSettings =
    v["debug-settings"] && realpathSync(v["debug-settings"]);
  if (
    v["debug-settings"] !== undefined &&
    (!debugSettings ||
      !v.wireguard ||
      image.kind !== "lineage" ||
      !v.provision ||
      !v.checksums ||
      boots !== 1 ||
      fixtures ||
      v.panel ||
      phoneUse ||
      linked ||
      manager ||
      v.snapshot ||
      v["restore-snapshot"] ||
      !existsSync(join(debugSettings, "DebugSettingsTests.apk")))
  )
    throw Error(
      "Use --debug-settings DIR only with a single, checksummed, provisioned Lineage --wireguard test and no other suites or snapshots",
    );
  const adb = Bun.which("adb"),
    emulator = Bun.which("emulator");
  if (!emulator || !adb) throw Error("Put emulator and adb on PATH");
  if (v.provision && image.kind !== "lineage")
    throw Error("--provision is only for disposable Lineage images");
  const root = resolve(import.meta.dir, "../..");
  let parent = resolve(v.out);
  while (!existsSync(parent)) parent = resolve(parent, "..");
  const destination = resolve(
    realpathSync(parent),
    relative(parent, resolve(v.out)),
  );
  if (destination === root || destination.startsWith(root + "/"))
    throw Error("Keep --out outside the manifest checkout");
  mkdirSync(v.out, { recursive: true });
  const dir = mkdtempSync(
    join(
      realpathSync(v.out),
      `${new Date().toISOString().replace(/[:.]/g, "-")}-${image.kind}-`,
    ),
  );
  return {
    dir,
    image,
    checksums: v.checksums && realpathSync(v.checksums),
    fixtures,
    panel: v.panel && realpathSync(v.panel),
    interrupt,
    profileUsers,
    power: v.power,
    phoneUse,
    manager,
    linked,
    assistRole: v["assist-role"],
    selectionMenu,
    jellySelection,
    agent,
    liveT3,
    picker,
    manual,
    ask,
    localThreads,
    lockTask,
    cameraAsk,
    phoneRuntime,
    feature,
    restartRuntime,
    localAgent,
    fast: fast || !!agent,
    visual,
    debugSettings,
    wireguard: v.wireguard && realpathSync(v.wireguard),
    wgUsers: v["wg-users"],
    adb,
    emulator,
    port,
    timeout,
    boots,
    provision: v.provision,
    snapshot: v.snapshot || v["restore-snapshot"],
    restoreSnapshot: v["restore-snapshot"],
  };
}
type Config = ReturnType<typeof config>;

async function run(c: Config, cold: number, ids: Set<string>) {
  const home = join(c.dir, `cold-${cold}`);
  const serial = `emulator-${c.port}`,
    serverPort = c.port + 10000;
  if (c.localThreads) {
    const addresses = Object.values(networkInterfaces()).flat();
    if (
      !addresses.some((item) => item?.address === "127.0.0.1") ||
      addresses.some((item) => !item?.internal)
    )
      throw Error(
        "--this-phone requires an isolated network namespace with only loopback",
      );
  }
  const env = phone(home, c.image, c.adb, serverPort);
  const ports = [c.port, c.port + 1];
  requireFree([serverPort, ...ports]);
  const argv = [
    c.emulator,
    "-avd",
    "phone",
    "-port",
    String(c.port),
    "-wipe-data",
    "-no-snapshot-load",
    "-no-snapshot-save",
    ...(c.manual ? [] : ["-no-window"]),
    "-no-audio",
    "-no-boot-anim",
    "-no-metrics",
    "-camera-front",
    c.cameraAsk ? "emulated" : "none",
    ...(c.cameraAsk
      ? (await import("./camera-scene")).cameraArgs(home)
      : ["-camera-back", "none"]),
    "-gpu",
    "swiftshader",
    "-accel",
    "on",
    "-cores",
    "2",
    "-memory",
    "3072",
  ];
  const started = performance.now();
  const events: object[] = [];
  function record(step: string, data: object = {}) {
    const event = {
      step,
      elapsedMs: Math.round(performance.now() - started),
      ...data,
    };
    events.push(event);
    writeFileSync(
      join(home, "events.json"),
      JSON.stringify(events, null, 2) + "\n",
    );
    console.log(JSON.stringify({ cold, ...event }));
  }
  record("launch", { argv, serial, serverPort });
  const server = await startBridge(env, c.adb, serial, serverPort);
  let emulator: ReturnType<typeof service> | undefined;
  const owns = () => server.owns([serverPort]) && emulator?.owns(ports);

  async function adb(
    args: string[],
    ms = 15000,
    png = false,
    input?: Uint8Array,
  ) {
    if (!owns()) throw Error("Emulator or ADB listener unavailable");
    const child = spawn(
      env,
      [
        c.adb,
        "-H",
        "127.0.0.1",
        "-P",
        String(serverPort),
        "-s",
        serial,
        ...args,
      ],
      input,
    );
    const timer = setTimeout(() => child.kill("SIGKILL"), ms);
    try {
      const [code, out, err] = await Promise.all([
        child.exited,
        tail(
          child.stdout,
          c.ask || c.feature || png ? 16 * 1024 * 1024 : undefined,
        ),
        tail(child.stderr),
      ]);
      if (code !== 0 || out.truncated) {
        if (c.ask || c.feature || c.localThreads || c.localAgent)
          throw new AdbFailure("Image session bridge command failed");
        if (
          (c.jellySelection || c.manual) &&
          args[0] === "shell" &&
          (args[1]?.startsWith("am instrument ") ||
            args[1]?.startsWith("content call "))
        )
          throw new AdbFailure("Jelly instrumentation command failed");
        const name =
          args[0] === "shell" && args[1] === "-T"
            ? "probe-error.log"
            : "adb-error.log";
        // Keep the first helper error even if cleanup also fails.
        if (name !== "probe-error.log" || !existsSync(join(home, name)))
          log(join(home, name), err.bytes.toString());
        throw new AdbFailure(
          `adb ${args[0]} ${args[1] ?? ""} failed (${child.signalCode ?? code}, truncated=${out.truncated})`,
        );
      }
      return out.bytes;
    } finally {
      clearTimeout(timer);
    }
  }
  async function command(args: string[], ms?: number, input?: Uint8Array) {
    const apk = args[0] === "install" ? args.at(-1) : undefined;
    const hash = apk && (await sha256(apk));
    const result = (await adb(args, ms, false, input)).toString().trim();
    if (apk && /^Success$/m.test(result)) {
      if (hash !== (await sha256(apk)))
        throw Error("APK changed during installation");
      record("installed APK", { name: basename(apk), sha256: hash });
    }
    return result;
  }
  const shell = (cmd: string, ms?: number) => command(["shell", cmd], ms);
  async function boot(previous?: string) {
    const start = previous ? performance.now() : started;
    const deadline = start + c.timeout * 1000;
    if (previous) await command(["reboot"], Math.min(10000, c.timeout * 1000));
    let id = "";
    while (performance.now() < deadline) {
      if (owns()) {
        const budget = () =>
          Math.max(1, Math.min(5000, deadline - performance.now()));
        try {
          await command(["connect", `emu:${ports.join(",")}`], budget());
          const state = await shell(
            "getprop sys.boot_completed; cat /proc/sys/kernel/random/boot_id",
            budget(),
          );
          const [ready, uuid] = state.split(/\s+/);
          if (
            ready === "1" &&
            uuid !== previous &&
            /^[\da-f]{8}-(?:[\da-f]{4}-){3}[\da-f]{12}$/i.test(uuid)
          ) {
            id = uuid;
            break;
          }
        } catch {
          /* adbd can be offline or restarting until boot finishes */
        }
      }
      await Bun.sleep(
        Math.max(0, Math.min(1000, deadline - performance.now())),
      );
    }
    if (!id || performance.now() > deadline)
      throw Error(
        `${previous ? "Reboot" : "Boot"} timeout after ${c.timeout}s`,
      );
    if (ids.has(id)) throw Error("Reused boot ID");
    ids.add(id);
    record(previous ? "reboot" : "boot", {
      id,
      durationMs: Math.round(performance.now() - start),
    });
    const props = await shell("getprop");
    const get = (key: string) =>
      props
        .split("\n")
        .find((line) => line.startsWith(`[${key}]: [`))
        ?.slice(key.length + 5, -1) ?? "";
    const info = {
      fingerprint: get("ro.build.fingerprint"),
      product: get("ro.product.name"),
      abi: get("ro.product.cpu.abi"),
      version: get("ro.lineage.build.version"),
      type: get("ro.build.type"),
      api: get("ro.build.version.sdk"),
      qemu: get("ro.boot.qemu") || get("ro.kernel.qemu"),
      selinux: await shell("getenforce"),
    };
    record("identity", info);
    if (
      info.qemu !== "1" ||
      info.abi !== "x86_64" ||
      !info.fingerprint ||
      info.selinux !== "Enforcing"
    )
      throw Error("Expected an enforcing x86_64 emulator");
    if (
      c.image.kind === "lineage"
        ? info.fingerprint !== c.image.fingerprint ||
          info.product !== product ||
          info.version !== "24.0" ||
          info.type !== "userdebug" ||
          info.api !== "37"
        : !!info.version ||
          info.product === product ||
          info.api !== c.image.target.slice(8).split(".")[0]
    )
      throw Error("Image identity mismatch");
    return id;
  }
  async function crashCheck() {
    // Native backtraces often push the fatal marker well outside the last page.
    const crashes = await shell(
      "logcat -d -b crash -v brief -m 1 -e 'FATAL EXCEPTION|Fatal signal|Abort message:'",
    );
    if (/FATAL EXCEPTION|Fatal signal|Abort message:/i.test(crashes)) {
      if (!c.ask && !c.feature && !c.localThreads && !c.localAgent)
        log(join(home, "crash.log"), crashes);
      throw Error("Fatal error in crash buffer");
    }
    record("crash buffer checked");
  }
  async function screenshot(name: string) {
    try {
      const bytes = await adb(["exec-out", "screencap", "-p"], 15000, true);
      if (
        bytes.subarray(0, 8).toString("hex") !== "89504e470d0a1a0a" ||
        bytes.subarray(-8, -4).toString() !== "IEND"
      )
        throw Error("Invalid PNG");
      writeFileSync(join(home, name + ".png"), bytes);
      record("screenshot", { name, bytes: bytes.length });
    } catch {
      record("screenshot unavailable", { name });
    }
  }
  async function launch(name: string, intent: string) {
    // Lineage may still report Setup Wizard as HOME immediately after
    // sys.boot_completed. Never launch it or re-provision on a reboot.
    const resolveActivity = async () => {
      const resolved = await shell(
        `cmd package resolve-activity --brief ${intent}`,
        5000,
      );
      return { resolved, pkg: resolved.match(/^([\w.]+)\/[\w.$]+$/m)?.[1] };
    };
    let { resolved, pkg } = await resolveActivity();
    if (
      c.provision &&
      name === "after-reboot" &&
      pkg === "org.lineageos.setupwizard"
    ) {
      record("waiting for launcher");
      const until = performance.now() + 10000;
      do {
        await Bun.sleep(500);
        ({ resolved, pkg } = await resolveActivity());
      } while (
        pkg === "org.lineageos.setupwizard" &&
        performance.now() < until
      );
    }
    if (
      name === "browser" &&
      c.image.kind === "stock" &&
      !pkg &&
      resolved.includes("No activity found")
    ) {
      record("browser skipped", { reason: "Stock SDK has no browser handler" });
      return false;
    }
    if (
      !pkg ||
      /^(android|com.android.systemui)$|setupwizard|provision|resolver/i.test(
        pkg,
      ) ||
      (name === "settings" && pkg !== "com.android.settings") ||
      (name === "browser" &&
        c.image.kind === "lineage" &&
        pkg !== "org.lineageos.jelly")
    )
      throw Error(`${name} unavailable or ambiguous (${pkg ?? "unresolved"})`);
    const result = await shell(`am start -W ${intent}`, 30000);
    if (!/^Status: ok$/m.test(result)) throw Error(`${name} launch failed`);
    let focused = "",
      settling = false;
    for (let i = 0; i < 8; ++i) {
      const focus = await shell(
        "dumpsys window | grep -m 1 mCurrentFocus || true",
        5000,
      );
      focused = focus.match(/\bu\d+\s+([\w.]+)\//)?.[1] ?? "";
      if (focused === pkg && settling) {
        record(name, { pkg });
        if (!c.ask && !c.feature && !c.localThreads && !c.liveT3 && !c.picker)
          await screenshot(name);
        return true;
      }
      settling = focused === pkg;
      await Bun.sleep(settling ? 2000 : 500);
    }
    throw Error(
      `${name} focus mismatch: expected ${pkg}, saw ${focused || "none"}`,
    );
  }
  async function homeScreen(name: string) {
    await shell("input keyevent KEYCODE_WAKEUP");
    await shell("wm dismiss-keyguard");
    await launch(
      name,
      "-a android.intent.action.MAIN -c android.intent.category.HOME",
    );
  }
  const marker = "ThreadCheck" + crypto.randomUUID().slice(-12);
  async function network(bootId: string) {
    const nonce = crypto.randomUUID();
    const jelly =
      c.jellySelection || c.liveT3
        ? await import("./jelly-selection")
        : undefined;
    const visual = c.visual
      ? (await import("./visual-t3")).challenge()
      : undefined;
    const page = visual?.page ?? jelly?.jellyPage(marker);
    const browserPath = "/" + crypto.randomUUID();
    let networkSeen = false;
    let browserSeen = false;
    const web = Bun.serve({
      hostname: "127.0.0.1",
      port: 0,
      fetch(request) {
        const url = new URL(request.url);
        if (
          request.method !== "GET" ||
          url.search ||
          (url.pathname !== "/" + nonce && url.pathname !== browserPath)
        )
          return new Response(null, { status: 404 });
        if (url.pathname === browserPath) {
          browserSeen = true;
          if (page)
            return new Response(page, {
              headers: {
                "Content-Type": "text/html; charset=utf-8",
                "Cache-Control": "no-store",
                "Referrer-Policy": "no-referrer",
                "Content-Security-Policy":
                  "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'",
                Connection: "close",
              },
            });
        } else networkSeen = true;
        return new Response("JesusOS emulator network OK", {
          headers: { "Content-Type": "text/plain", Connection: "close" },
        });
      },
    });
    try {
      const request = `printf 'GET /${nonce} HTTP/1.1\\r\\nHost: 10.0.2.2:${web.port}\\r\\nConnection: close\\r\\n\\r\\n' | toybox nc -w 5 10.0.2.2 ${web.port}`;
      const start = performance.now();
      let reachable = false;
      while (performance.now() - start < 45000) {
        try {
          const response = await shell(request, 7000);
          if (networkSeen && response.includes("JesusOS emulator network OK")) {
            reachable = true;
            break;
          }
        } catch {
          /* Android may still be bringing up its first route. */
        }
        owns();
        await Bun.sleep(1000);
      }
      if (!reachable) {
        log(
          join(home, "routes.log"),
          await shell("ip -4 route show table all", 5000),
        );
        throw Error("Loopback fixture unreachable from guest");
      }
      record("network", {
        host: "10.0.2.2",
        durationMs: Math.round(performance.now() - start),
      });
      const opened = await launch(
        "browser",
        `-a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d http://10.0.2.2:${web.port}${browserPath}`,
      );
      if (opened) {
        for (let i = 0; i < 15 && !browserSeen; i++) {
          owns();
          await Bun.sleep(1000);
        }
        record("browser fixture", { requested: browserSeen });
        if (!browserSeen && c.image.kind === "lineage")
          throw Error("Browser did not request the local fixture");
        if (c.agent && c.jellySelection) {
          const dir = c.jellySelection;
          if (c.agent === "offline" || c.agent === "parcel") {
            const { runPhoneTests } = await import("./phone-offline");
            const tests =
              c.agent === "offline"
                ? []
                : await Promise.all(
                    (["failing", "fixed"] as const).map(async (buildId, i) => ({
                      taskId: "task-001",
                      attemptId: "attempt-00" + (i + 1),
                      buildId,
                      apkSha256: await sha256(join(dir, buildId + ".apk")),
                    })),
                  );
            const reports = await runPhoneTests(
              dir,
              bootId,
              command,
              record,
              tests,
            );
            if (
              c.agent === "parcel" &&
              (reports[0]?.result !== "fail" || reports[1]?.result !== "pass")
            )
              throw Error("Expected a Parcel regression and recovery");
          } else {
            const { phoneAgent } = await import("./phone-agent");
            await phoneAgent(
              dir,
              bootId,
              command,
              record,
              c.agent === "visual"
                ? "visual"
                : c.agent === "calculator"
                  ? "calculator"
                  : "semantic",
            );
          }
        } else if (c.ask || c.picker) {
          const { askScreen } = await import("./ask-screen");
          await askScreen(
            c.jellySelection,
            bootId,
            command,
            record,
            c.picker,
            c.fast,
          );
        } else if (visual && c.liveT3) {
          const { testVisualT3 } = await import("./visual-t3");
          await testVisualT3(
            c.jellySelection,
            c.liveT3,
            bootId,
            command,
            record,
            visual.order,
          );
        } else if (jelly) {
          if (c.liveT3) {
            const { testLiveT3 } = await import("./live-t3");
            await testLiveT3(
              c.jellySelection,
              c.liveT3,
              marker,
              bootId,
              command,
              record,
            );
          } else if (c.jellySelection)
            await jelly.testJellySelection(
              c.jellySelection,
              marker,
              command,
              record,
              "select",
            );
        }
      }
    } finally {
      web.stop(true);
    }
  }

  try {
    const display = c.manual
      ? {
          ...env,
          DISPLAY: process.env.DISPLAY,
          XAUTHORITY: process.env.XAUTHORITY,
        }
      : env;
    emulator = service(display, argv, join(home, "emulator.log"));
    const id = await boot();
    const pid = await shell("pidof system_server");
    let persistAfter = 0;
    if (c.provision) {
      // The wizard may still be advancing between steps at boot_completed.
      // Disabling its NEXT handler mid-transition can crash the active step.
      // Force-stopping HOME alone lets Android immediately relaunch it.
      await shell("input keyevent KEYCODE_WAKEUP");
      await shell("wm dismiss-keyguard");
      const until = performance.now() + 12000;
      let stable = false;
      for (;;) {
        const focus = await shell(
          "dumpsys window | grep -m 1 mCurrentFocus || true",
          3000,
        );
        const welcome =
          /\bu0 org\.lineageos\.setupwizard\/(?:org\.lineageos\.setupwizard)?\.WelcomeActivity\b/.test(
            focus,
          );
        if (stable && welcome) break;
        if (performance.now() >= until)
          throw Error("Setup Wizard did not settle at Welcome");
        stable = welcome;
        await Bun.sleep(500);
      }
      record("setup wizard ready");
      // Android only permits the shell to disable whole non-test packages.
      const status = await shell(
        "pm disable-user --user 0 org.lineageos.setupwizard",
      );
      if (!status.includes("disabled-user"))
        throw Error("Test provisioning failed");
      await shell("settings put global device_provisioned 1");
      await shell("settings put secure user_setup_complete 1");
      record("test provisioning");
      if (c.jellySelection && (c.ask || c.picker)) {
        const { setupAgent } = await import("./ask-screen");
        await setupAgent(c.jellySelection, id, command, record, c.fast);
      }
      // PackageManager schedules the per-user write with a ten-second delay.
      // Give it time to persist before freezing RAM or restarting Android.
      persistAfter = performance.now() + 12000;
    }
    if (c.localAgent) {
      const { testLocalAgent } = await import("./local-agent");
      await testLocalAgent(c.localAgent, id, command, record);
      await crashCheck();
      record("passed");
      return;
    }
    await homeScreen("home");
    const awaitPersistence = async () => {
      const remaining = persistAfter - performance.now();
      if (remaining > 0) await Bun.sleep(Math.ceil(remaining));
    };
    if (c.feature && c.jellySelection) {
      const { setupAgent } = await import("./ask-screen");
      await setupAgent(c.jellySelection, id, command, record, true);
      if (c.phoneRuntime) {
        const { checkPhoneRuntime } = await import("./lock-driver");
        await checkPhoneRuntime(id, command, record);
      }
      if (c.cameraAsk) {
        const { testCamera } = await import("./camera-driver");
        const { aimCamera, changeFrame } = await import("./camera-scene");
        await aimCamera(command);
        await testCamera(
          id,
          command,
          record,
          () => changeFrame(command),
          async () => {
            // Evidence of the disposable virtual scene only. Never inspect the
            // composer, keyguard, other apps, or a physical camera.
            await Bun.sleep(5000);
            const focus = await shell(
              "dumpsys window | grep -m 1 mCurrentFocus || true",
            );
            const aperture = focus.includes("org.lineageos.aperture/");
            const top = (
              await shell(
                "dumpsys activity activities | grep -m 1 topResumedActivity || true",
              )
            ).match(/ u0 ([A-Za-z0-9._]+\/[A-Za-z0-9._]+)/)?.[1];
            const errors = (
              await shell(
                "logcat -b crash -d -v brief | grep -iE 'Caused by:|Exception:|Process:' | head -8 || true",
              )
            ).match(/[.a-zA-Z]+(?:Exception|Error):/g);
            record("Camera diagnostics", { top, errors });
            record("Virtual viewfinder", {
              aperture,
              permissions: focus.includes("permissioncontroller/"),
            });
            if (aperture) await screenshot("virtual-camera");
          },
        );
      } else if (c.lockTask) {
        const { testLock } = await import("./lock-driver");
        const { setupDarkThemeLab, runDarkThemeModel } = await import(
          "./phone-agent"
        );
        const restore = await setupDarkThemeLab(
          c.lockTask,
          id,
          command,
          record,
        );
        try {
          await testLock(id, command, record, async () => {
            if ((await runDarkThemeModel(id, command, record)) !== 1)
              throw Error("Expected one verified switch change");
          });
        } finally {
          await restore();
        }
      }
      await crashCheck();
      record("passed");
      return;
    }
    if (c.localThreads && c.jellySelection) {
      record("Loopback-only host network", {});
      const { thisPhone } = await import("./this-phone");
      await thisPhone(
        c.jellySelection,
        id,
        command,
        record,
        async () => {
          await awaitPersistence();
          await crashCheck();
          const next = await boot(id);
          await homeScreen("after-reboot");
          return next;
        },
        c.restartRuntime,
      );
      await crashCheck();
      record("passed");
      return;
    }
    let verifyRewind: (() => Promise<void>) | undefined;
    if (c.snapshot && cold === c.boots) {
      await awaitPersistence();
      const result = await command(
        ["emu", "avd", "snapshot", "save", "clean"],
        90000,
      );
      const list = await command(["emu", "avd", "snapshot", "list"]);
      if (/^KO/m.test(result) || /^KO/m.test(list) || !/\bclean\b/.test(list))
        throw Error("Snapshot save not confirmed");
      record("snapshot", { name: "clean" });
      if (c.restoreSnapshot) {
        const { restoreSnapshot } = await import("./snapshot");
        const { afterReboot, ...restore } = await restoreSnapshot(
          command,
          ports,
          id,
          pid,
          c.timeout * 1000,
        );
        verifyRewind = afterReboot;
        record("snapshot restored", restore);
        await homeScreen("after-restore");
        await crashCheck();
      }
    }
    if (c.agent === "theme" && c.jellySelection) {
      // Leave Settings unopened. The first launch must come from the model.
      const { testDarkTheme } = await import("./phone-agent");
      await testDarkTheme(c.jellySelection, id, command, record);
    } else {
      await launch("settings", "-a android.settings.SETTINGS");
      await network(id);
    }
    if (!/^\d+$/.test(pid) || pid !== (await shell("pidof system_server")))
      throw Error("system_server restarted");
    record("system_server stable", { pid });
    await crashCheck();
    const panel = cold === c.boots && c.panel;
    if (panel) {
      const { testPanel } = await import("./panel");
      await testPanel(
        panel,
        c.image.kind === "lineage",
        "before",
        command,
        record,
        c.power,
      );
      if (pid !== (await shell("pidof system_server")))
        throw Error("Guest restarted during panel tests");
      await crashCheck();
    }
    await awaitPersistence();
    const rebooted = await boot(id);
    if (c.provision) {
      const disabled = await shell(
        "pm list packages -d --user 0 org.lineageos.setupwizard",
      );
      if (
        !disabled.split(/\r?\n/).includes("package:org.lineageos.setupwizard")
      )
        throw Error("Test provisioning did not survive reboot");
      record("test provisioning persisted");
    }
    await homeScreen("after-reboot");
    if (verifyRewind) {
      await verifyRewind();
      record("snapshot disk verified", { marker: "absent" });
    }
    await crashCheck();
    const rebootedPid = await shell("pidof system_server");
    const postRebootPanel = panel || c.interrupt;
    if ((postRebootPanel || c.jellySelection) && c.image.kind === "lineage") {
      // The test-key warning can interrupt the first popup just after unlock.
      // Let it expire normally, without dismissing any alert.
      await Bun.sleep(8000);
      await crashCheck();
    }
    if (!c.agent && c.jellySelection && (c.ask || c.picker)) {
      const { checkAfterReboot } = await import("./ask-screen");
      await checkAfterReboot(rebooted, command, record, c.fast);
    }
    if (
      c.jellySelection &&
      !c.ask &&
      !c.localThreads &&
      !c.liveT3 &&
      !c.picker
    ) {
      const { testJellySelection } = await import("./jelly-selection");
      await testJellySelection(
        c.jellySelection,
        marker,
        command,
        record,
        "reopen",
      );
    }
    if (postRebootPanel) {
      const { testPanel } = await import("./panel");
      await testPanel(
        postRebootPanel,
        c.image.kind === "lineage",
        c.interrupt ? "interrupt" : "after",
        command,
        record,
      );
    }
    if (c.profileUsers) {
      const { testProfileUsers } = await import("./profile-users");
      await testProfileUsers(c.profileUsers, rebooted, command, record);
    }
    if (c.fixtures && cold === c.boots) {
      const { testFixtures } = await import("./fixtures");
      await testFixtures(c.fixtures, command, record);
      if (c.assistRole) {
        const { testAssistRole } = await import("./assist-role");
        await testAssistRole(command, record);
      }
    }
    if (c.phoneUse && cold === c.boots) {
      const { testPhoneUse } = await import("./phone-use");
      await testPhoneUse(c.phoneUse, command, record, !!c.fixtures);
    }
    if (cold === c.boots && c.linked) {
      const { testLinked } = await import("./linked");
      await testLinked(c.linked, command, record);
    }
    if (cold === c.boots && c.selectionMenu) {
      const { testSelectionMenu } = await import("./selection-menu");
      await testSelectionMenu(c.selectionMenu, command, record);
    }
    if (cold === c.boots && c.manager) {
      const { testManager } = await import("./manager");
      await testManager(c.manager, command, record);
    }
    if (cold === c.boots && c.wireguard) {
      const { testWireGuard, profileTests } = await import("./wireguard");
      const dir = c.wireguard;
      const runOwnerProbe = () =>
        testWireGuard(
          dir,
          home,
          command,
          record,
          env,
          c.debugSettings ? rebooted : undefined,
        );
      const debugSettings = c.debugSettings;
      if (debugSettings) {
        const { withDebugSettings } = await import("./debug-settings");
        const withDebug = (probe: () => Promise<void>) =>
          withDebugSettings(debugSettings, rebooted, command, record, probe);
        if (c.wgUsers) {
          // Provision and remove users under the ordinary shell on this boot.
          const { withProbeUsers } = await import("./profile-users");
          await withProbeUsers(
            dir,
            rebooted,
            command,
            record,
            async (users) => {
              await withDebug(() =>
                testWireGuard(dir, home, command, record, env, rebooted, users),
              );
            },
          );
        } else await withDebug(runOwnerProbe);
      } else await runOwnerProbe();
      if (!c.wgUsers) await profileTests(dir, command, record);
    }
    if (
      cold === c.boots &&
      (postRebootPanel ||
        c.jellySelection ||
        c.profileUsers ||
        c.fixtures ||
        c.phoneUse ||
        c.linked ||
        c.selectionMenu ||
        c.manager ||
        c.wireguard)
    ) {
      await crashCheck();
      if (
        !/^\d+$/.test(rebootedPid) ||
        rebootedPid !== (await shell("pidof system_server")) ||
        rebooted !== (await shell("cat /proc/sys/kernel/random/boot_id"))
      )
        throw Error("Guest restarted during acceptance");
    }
    record("passed");
  } catch (error) {
    record("failed", { error: String(error) });
    if (c.ask || c.feature || c.picker || c.localThreads || c.localAgent)
      throw error;
    try {
      const logs = await command(
        [
          "logcat",
          "-d",
          "-t",
          "200",
          "-b",
          "system",
          "-b",
          "crash",
          "-s",
          "ActivityManager:W",
          "ActivityTaskManager:W",
          "AndroidRuntime:E",
          "WindowManager:W",
        ],
        5000,
      );
      log(join(home, "failure.log"), logs);
      // A failed Jelly phase may have stopped on the assistant's private draft.
      if (!c.jellySelection && !c.liveT3) await screenshot("failure");
    } catch {
      /* Host logs still cover failures before adbd is accessible. */
    }
    throw error;
  } finally {
    try {
      await emulator?.stop();
    } finally {
      try {
        await server.stop();
      } finally {
        removeAuth(home);
      }
    }
  }
}

async function main() {
  process.umask(0o077);
  const configValue = config(),
    ids = new Set<string>();
  console.log(`Evidence: ${configValue.dir}`);
  const summary = {
    ...configValue,
    started: new Date().toISOString(),
    images: {} as Record<string, string>,
    passed: 0,
    error: "",
  };
  try {
    if (configValue.image.kind === "lineage")
      summary.images = await verifyImages(
        configValue.image.dir,
        configValue.checksums,
      );
    for (let n = 1; n <= configValue.boots; n++) {
      await run(configValue, n, ids);
      summary.passed++;
    }
  } catch (error) {
    summary.error = String(error);
    throw error;
  } finally {
    writeFileSync(
      join(configValue.dir, "summary.json"),
      JSON.stringify(
        { ...summary, finished: new Date().toISOString() },
        null,
        2,
      ) + "\n",
    );
  }
}
main().catch((error) => {
  console.error(String(error));
  process.exitCode = 1;
});
