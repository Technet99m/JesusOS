import { expect, test } from "bun:test";
import {
  askScreen,
  bridge,
  checkAfterReboot,
  setupAgent,
  withImageHost,
} from "./ask-screen";
import type { AskRequest } from "./ask-model";
import { testCamera } from "./camera-driver";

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

const app = "org.jesusos.assistant";
const voice = app + "/.JesusVoiceService";
const other = "org.example.assistant";

// A guest with just enough state to follow the role, voice service and screen access.
function guest(options: {
  integrated: boolean;
  holder?: string;
  access?: string;
  shared?: boolean;
  mode?: string;
  voice?: string;
  // Android grants access along with the role or Enable, without a request.
  implicit?: boolean;
  fail?: string;
}) {
  const s = {
    holder: options.holder ?? (options.integrated ? app : ""),
    voice: options.voice ?? (options.integrated ? voice : ""),
    access: options.access ?? "ignore",
    mode: options.mode ?? "undecided",
    focus: "",
    gesture: options.mode === "ready",
  };
  const calls: string[] = [];
  const events: [string, object | undefined][] = [];
  const permission =
    "com.android.permissioncontroller/com.android.permissioncontroller.role.ui.";
  function phase(name: string) {
    if (name === "ask_off") {
      s.mode = "off";
      s.gesture = false;
    }
    if (name === "ask_enable") {
      s.mode = "enabled";
      s.focus =
        permission +
        (s.holder === app
          ? "v37.RequestReadScreenContextActivity"
          : "DefaultAppActivity");
      if (options.implicit) s.access = "allow";
    }
    if (name === "ask_grant" || name === "ask_access") {
      expect(s.holder).toBe(app);
      s.access = "allow";
      s.gesture = true;
      if (name === "ask_grant") s.mode = "ready";
    }
    return name === options.fail
      ? "INSTRUMENTATION_RESULT: result=FAIL\nINSTRUMENTATION_CODE: 0"
      : "INSTRUMENTATION_RESULT: passed=" +
          name +
          "\nINSTRUMENTATION_RESULT: result=PASS\nINSTRUMENTATION_CODE: -1";
  }
  const command = async (args: string[]) => {
    if (args[0] === "install") return "Success";
    const line = args
      .slice(1)
      .join(" ")
      .replace(/ \|\| true$/, "");
    calls.push(line);
    if (line.includes("boot_id"))
      return "test 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1";
    const run = /^am instrument .* phase (\w+)/.exec(line)?.[1];
    if (run) return phase(run);
    if (line.includes("--method mode"))
      return "Result: Bundle[{data=" + s.mode + "}]";
    if (line.includes("--method status")) return "Result: Bundle[{data=idle}]";
    if (line.endsWith("--method connect"))
      return "Result: Bundle[{data=connected}]";
    if (line.endsWith("--method disconnect"))
      return "Result: Bundle[{data=disconnected}]";
    if (line === "pidof com.android.systemui") return "521";
    if (line === "input keyevent KEYCODE_HOME") return "";
    if (line.includes("--method diagnostics"))
      return s.mode === "off"
        ? "Result: Bundle[{data=}]"
        : "Voice service: active\nScreen access: granted, gesture on";
    if (line.startsWith("pm path"))
      return "package:/product/app/JesusAssistant/JesusAssistant.apk";
    if (line.startsWith("pm list packages -U"))
      return `package:${app}.fixture uid:10199\npackage:${app} uid:10123`;
    if (line === "pm list packages --user 0 --uid 10123")
      return (
        `package:${app} uid:10123` +
        (options.shared ? `\npackage:${other} uid:10123` : "")
      );
    if (line.startsWith("cmd appops get"))
      return s.access === "ignore"
        ? "No operations.\nDefault mode: ignore"
        : "Uid mode: READ_SCREEN_CONTEXT: " + s.access;
    if (line.startsWith("cmd appops set")) {
      expect(line).toBe(
        `cmd appops set --user 0 --uid ${app} READ_SCREEN_CONTEXT ignore`,
      );
      s.access = "ignore";
      return "";
    }
    if (line.startsWith("cmd role get-role-holders")) return s.holder;
    if (line.startsWith("cmd role add-role-holder")) {
      s.holder = app;
      s.voice = voice;
      return "";
    }
    if (line.startsWith("cmd role remove-role-holder")) {
      s.holder = s.voice = "";
      return "";
    }
    if (line.startsWith("cmd overlay lookup"))
      return options.integrated ? app : "";
    if (
      /^settings .* get secure (voice_interaction_service|assistant)$/.test(
        line,
      )
    )
      return s.voice;
    if (line.includes("mCurrentFocus"))
      return `mCurrentFocus=Window{1 u0 ${s.focus}}`;
    if (line.startsWith("am start")) {
      s.focus = line.includes("ParcelActivity")
        ? "org.jesusos.jellyselectiontests/.ParcelActivity"
        : s.mode === "undecided"
          ? app + "/.AgentSetupActivity"
          : app + "/.AssistActivity";
      return "";
    }
    if (line === "input keyevent KEYCODE_ASSIST") {
      s.focus = app + (s.gesture ? "/.AskActivity" : "/.T3Activity");
      return "";
    }
    if (line === "input keyevent KEYCODE_BACK") return "";
    if (line.startsWith("dumpsys voiceinteraction"))
      return s.voice
        ? "mService=android.service.voice.IVoiceInteractionService"
        : "";
    if (line.startsWith("dumpsys package"))
      return `    enabledComponents:\n      ${app}.JesusVoiceService`;
    if (line.startsWith("dumpsys power")) return "  mWakefulness=Awake";
    if (line.startsWith("dumpsys window policy")) return "  showing=false";
    throw Error("Unexpected command: " + line);
  };
  const record = (step: string, data?: object) => {
    events.push([step, data]);
  };
  const changes = () =>
    calls.filter((line) =>
      /^cmd role (add|remove)|^cmd appops set|KEYCODE_BACK|^settings .* (put|delete)/.test(
        line,
      ),
    );
  return { s, command, record, events, calls, changes };
}

test.concurrent(
  "agent setup keeps the image's default assistant and never assigns it",
  async () => {
    const g = guest({ integrated: true });
    await setupAgent("/apk", "test", g.command, g.record, true);
    expect(g.changes()).toEqual([]);
    expect(g.s).toMatchObject({ holder: app, mode: "ready", access: "allow" });
    expect(g.events.at(-1)).toEqual([
      "Agent mode ready",
      { role: "image default", diagnostics: true },
    ]);
  },
  15000,
);

test.concurrent(
  "agent setup still assigns the role on an older image",
  async () => {
    const g = guest({ integrated: false });
    await setupAgent("/apk", "test", g.command, g.record, true);
    expect(g.changes()).toEqual([
      "cmd role add-role-holder --user 0 android.app.role.ASSISTANT " + app,
      "input keyevent KEYCODE_BACK",
    ]);
    expect(g.s.mode).toBe("ready");
    expect(g.events.at(-1)?.[1]).toMatchObject({ role: "test assignment" });
  },
  15000,
);

test.concurrent(
  "declining agent mode leaves the role and access alone",
  async () => {
    for (const integrated of [true, false]) {
      const g = guest({ integrated });
      await setupAgent("/apk", "test", g.command, g.record, false);
      expect(g.changes()).toEqual([]);
      expect(g.s).toMatchObject({
        holder: integrated ? app : "",
        mode: "off",
        access: "ignore",
      });
    }
  },
);

test.concurrent(
  "setup and questions refuse unsafe starting states",
  async () => {
    const cases = [
      [{ holder: other }, "Another assistant"],
      [{ shared: true }, "Unexpected assistant UID"],
      [{ access: "allow" }, "Screen access is not off"],
      [{ access: "default" }, "Screen access is not off"],
      [{ access: "foreground" }, "Screen access is not off"],
    ] as const;
    for (const [fault, message] of cases) {
      const g = guest({ integrated: true, ...fault });
      await expect(
        setupAgent("/apk", "test", g.command, g.record, true),
      ).rejects.toThrow(message);
      for (const picker of [true, false])
        await expect(
          askScreen("/apk", "test", g.command, g.record, picker),
        ).rejects.toThrow(message);
      expect(g.changes()).toEqual([]);
      expect(g.calls.join()).not.toContain("am instrument");
    }
  },
);

test.concurrent(
  "access that appears without Android's request fails setup",
  async () => {
    for (const integrated of [true, false]) {
      const g = guest({ integrated, implicit: true });
      await expect(
        setupAgent("/apk", "test", g.command, g.record, true),
      ).rejects.toThrow("Screen access is not off");
      expect(g.calls.join()).not.toContain("ask_grant");
    }
  },
  15000,
);

test.concurrent(
  "the photo picker works with and without a default assistant",
  async () => {
    for (const integrated of [true, false]) {
      const g = guest({ integrated, mode: "off" });
      await askScreen("/apk", "test", g.command, g.record, true);
      expect(g.changes()).toEqual([]);
      expect(g.events.at(-1)?.[0]).toBe("Photo removed");
      expect(g.calls.join()).not.toContain("--method connect");
    }
  },
);

// Stops at the review, before anything could be approved or sent to a model.
test.concurrent(
  "question cleanup revokes access and restores the original role",
  async () => {
    for (const integrated of [true, false]) {
      const g = guest({ integrated, mode: "off", fail: "ask_cancel" });
      await expect(
        askScreen("/apk", "test", g.command, g.record, false),
      ).rejects.toThrow("Question UI failed at ask_cancel");
      expect(g.calls.join()).toContain("phase ask_access");
      expect(g.changes().filter((line) => line.includes("role"))).toHaveLength(
        integrated ? 0 : 2,
      );
      expect(g.s).toMatchObject({
        holder: integrated ? app : "",
        voice: integrated ? voice : "",
        access: "ignore",
      });
      expect(g.events.at(-1)).toEqual([
        "Assistant role restored",
        { imageDefault: integrated },
      ]);
    }
  },
  15000,
);

test.concurrent(
  "reboot failures report fixed state without raw values",
  async () => {
    const cleared = guest({
      integrated: false,
      holder: app,
      mode: "enabled",
      access: "allow",
    });
    await expect(
      checkAfterReboot("test", cleared.command, cleared.record, true, 1),
    ).rejects.toThrow("voice service is not selected");
    expect(cleared.events.at(-1)).toEqual([
      "Agent mode not restored",
      {
        expected: "ready",
        mode: "enabled",
        role: "assistant",
        voiceService: "none",
        serviceBound: "no",
        serviceEnabled: "yes",
        screenAccess: "allowed",
        awake: "yes",
        locked: "false",
      },
    ]);

    const replaced = guest({
      integrated: true,
      mode: "enabled",
      voice: other + "/.Private",
    });
    await expect(
      checkAfterReboot("test", replaced.command, replaced.record, true, 1),
    ).rejects.toThrow(/^Timeout at persistent mode$/);
    expect(replaced.events.at(-1)?.[1]).toMatchObject({
      voiceService: "other",
      screenAccess: "denied",
    });
    expect(JSON.stringify(replaced.events)).not.toContain(other);
  },
);

test.concurrent(
  "reboot requires the default role and rejects another holder",
  async () => {
    const off = guest({ integrated: true, mode: "off" });
    await checkAfterReboot("test", off.command, off.record, false);
    expect(off.events.at(-1)).toEqual([
      "Agent choice persisted",
      { state: "off" },
    ]);

    const old = guest({ integrated: false, mode: "off" });
    await checkAfterReboot("test", old.command, old.record, false);

    const lost = guest({ integrated: true, holder: "", mode: "off" });
    await expect(
      checkAfterReboot("test", lost.command, lost.record, false),
    ).rejects.toThrow("Assistant role lost");

    const foreign = guest({ integrated: true, holder: other, mode: "ready" });
    await expect(
      checkAfterReboot("test", foreign.command, foreign.record, true),
    ).rejects.toThrow("Another assistant");
  },
);

test("after reboot revoke phone access in Agents settings and return to chat", async () => {
  const g = guest({ integrated: true, mode: "ready", access: "allow" });
  await checkAfterReboot("test", g.command, g.record, true);
  expect(g.calls.join()).toContain(app + "/.AgentSettingsActivity");
  expect(g.calls.join()).toContain("phase ask_off");
  expect(g.s.mode).toBe("off");
  expect(g.s.focus).toBe(app + "/.T3Activity");
  expect(g.events.at(-1)).toEqual([
    "Stopped after reboot",
    { diagnostics: false, outbox: "idle" },
  ]);
});

test("the image lab renews only on request and disconnects on failure", async () => {
  const g = guest({ integrated: true });
  await expect(
    withImageHost(g.command, "test", async (renew) => {
      await renew();
      throw Error("cancel");
    }),
  ).rejects.toThrow("cancel");
  expect(
    g.calls
      .filter((line) => line.includes("--method "))
      .map((line) => line.split(" ").at(-1)),
  ).toEqual(["connect", "connect", "disconnect"]);
});

test("an unconfirmed image host cannot run the lab", async () => {
  const g = guest({ integrated: true });
  let ran = false;
  const lost = async (args: string[]) => {
    const answer = await g.command(args);
    return args.join(" ").endsWith("--method connect")
      ? "Result: Bundle[{}]"
      : answer;
  };
  await expect(
    withImageHost(lost, "test", async () => {
      ran = true;
    }),
  ).rejects.toThrow("Image host connect failed");
  expect(ran).toBeFalse();
  expect(g.calls.join()).toContain("--method disconnect");
});

test("loss of the guest at disconnect preserves a lab failure and fails a successful lab", async () => {
  const g = guest({ integrated: true });
  const interrupted = async (args: string[]) => {
    if (args.join(" ").endsWith("--method disconnect"))
      throw Error("guest gone");
    return g.command(args);
  };
  await expect(
    withImageHost(interrupted, "test", async () => {
      throw Error("question stopped");
    }),
  ).rejects.toThrow("question stopped");
  await expect(
    withImageHost(interrupted, "test", async () => {}),
  ).rejects.toThrow("guest gone");
});

test("losing phone access after taking a lab photo prevents the automated send", async () => {
  const g = guest({ integrated: true, mode: "ready" });
  const phases: string[] = [];
  const command = async (args: string[]) => {
    const line = args.slice(1).join(" ");
    if (line.startsWith("pm path"))
      return "package:/product/app/Aperture/Aperture.apk";
    if (line.startsWith("content query")) return "No result found.";
    if (line.startsWith("dumpsys package")) {
      return line.match(/android\.permission\.[A-Z_]+/)?.[0] + ": granted=true";
    }
    if (line.startsWith("am start") || line.startsWith("am force-stop"))
      return "";
    const phase = /-e phase (camera_\w+)/.exec(line)?.[1];
    if (phase) {
      phases.push(phase);
      if (phases.length === 3) g.s.mode = "off";
    }
    return g.command(args);
  };
  await expect(
    testCamera("test", command, g.record, async () => {}),
  ).rejects.toThrow("Camera test requires phone access");
  expect(phases).toEqual(["camera_open", "camera_close", "camera_open"]);
  expect(g.calls.join()).toContain("--method disconnect");
});

test("a locked guest refuses scripted renewal without a fallback delivery", async () => {
  const g = guest({ integrated: true });
  let connected = false;
  const command = async (args: string[]) => {
    const reply = await g.command(args);
    if (args.join(" ").endsWith("--method connect")) {
      if (connected) return "Result: Bundle[{data=refused}]";
      connected = true;
    }
    return reply;
  };
  await expect(
    withImageHost(command, "test", async (renew) => {
      await renew();
      throw Error("unexpected send");
    }),
  ).rejects.toThrow("Phone unavailable for image questions");
  expect(g.calls.at(-1)).toContain("--method disconnect");
});
