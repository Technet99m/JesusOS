import { frames } from "./camera-scene";
import { bridge, mode, withImageHost } from "./ask-screen";
import { checkLineageShell } from "./identity";
import type { RecordStep } from "./live-t3";

type Command = (
  args: string[],
  ms?: number,
  input?: Uint8Array,
) => Promise<string>;
const camera = "org.lineageos.aperture";
const driver = "org.jesusos.jellyselectiontests";
// Aperture checks both permissions at startup, even for a still preview.
// The disposable emulator runs with -no-audio and synthetic cameras.
const permissions = [
  "android.permission.CAMERA",
  "android.permission.RECORD_AUDIO",
];

export const question =
  "What three-digit number is on the wall poster? Reply with only the number.";

/**
 * Asks about two different photos from the real camera app. Before this, the
 * caller installs JellySelectionTests.apk, enables agent mode and points the
 * back camera at the first poster on the emulator's virtual scene.
 *
 * Only the queued question and image go to the model. changeFrame shows the second
 * poster.
 */
export async function testCamera(
  boot: string,
  command: Command,
  record: RecordStep,
  changeFrame: () => Promise<void>,
  inspect?: () => Promise<void>,
) {
  const sh = (line: string, ms = 12000) => command(["shell", line], ms);
  const host = bridge(command, boot);

  async function expectStatus(expected: "idle" | "queued") {
    // The photo is encoded before the host can see the request.
    const until = performance.now() + 10000;
    while ((await host.status()) !== expected) {
      if (performance.now() >= until)
        throw Error("Camera request is not " + expected);
      await Bun.sleep(300);
    }
  }
  async function phase(name: string, args = "") {
    const lines = (
      await sh(
        `am instrument -w -r --user 0 -e phase ${name} -e question '${question}'${args} ${driver}/.CameraTests`,
        100000,
      )
    ).split(/\r?\n/);
    if (
      !lines.includes("INSTRUMENTATION_RESULT: result=PASS") ||
      !lines.includes("INSTRUMENTATION_RESULT: passed=" + name) ||
      lines.at(-1) !== "INSTRUMENTATION_CODE: -1"
    ) {
      const field = (pattern: RegExp) => lines.join("\n").match(pattern)?.[1];
      const issue = field(/^INSTRUMENTATION_RESULT: failed=([a-z_]{1,32})$/m);
      const line = field(/^INSTRUMENTATION_RESULT: line=(\d{1,5})$/m);
      throw Error(
        `Camera UI failed at ${name} (${issue ?? "unknown"}) line ${line ?? "?"}`,
      );
    }
    record("Camera phone", { phase: name });
  }
  async function granted(permission: string) {
    const line = await sh(
      `dumpsys package ${camera} | grep -m 1 '${permission}: granted=' || true`,
    );
    return line.includes(permission + ": granted=true");
  }
  // Only compared here. Never record what is in the gallery.
  async function gallery() {
    const rows = [];
    for (const kind of ["images", "video"])
      rows.push(
        await sh(
          `content query --user 0 --uri content://media/external/${kind}/media --projection _id`,
        ),
      );
    if (!rows.every((r) => /^(No result found\.|Row: 0 _id=\d+)/.test(r)))
      throw Error("Gallery unavailable");
    return rows.join("\n");
  }
  // Sends the question, answers it, and checks that answer on the phone.
  let previous = "";
  let frameHash = "";
  async function ask(expected: string, renew: () => Promise<void>) {
    await renew();
    await phase("camera_send");
    await expectStatus("queued");
    const answer = (
      await host.deliver((input) => {
        const next = new Bun.CryptoHasher("sha256")
          .update(input.png)
          .digest("hex");
        if (
          input.source !== "Aperture" ||
          input.question !== question ||
          input.previousQuestion !== (previous ? question : "") ||
          input.previousAnswer !== previous ||
          next === frameHash
        )
          throw Error("Unexpected camera request or repeated frame");
        frameHash = next;
      })
    ).trim();
    if ((answer.match(/\d+/g) ?? []).join() !== expected)
      throw Error("The model did not read this photo's number");
    const digest = new Bun.CryptoHasher("sha256").update(answer).digest("hex");
    previous = answer;
    const args = ` -e number ${expected} -e digest ${digest}`;
    await phase("camera_answer", args);
    await expectStatus("idle");
    return args;
  }

  await checkLineageShell(command, boot);
  if (
    (await sh("pm path --user 0 " + camera)) !==
    "package:/product/app/Aperture/Aperture.apk"
  )
    throw Error("Expected the preinstalled camera");
  await expectStatus("idle");
  const added: string[] = [];
  const before = await gallery();
  let failed = true;
  try {
    // Granted before the first launch, so the camera shows no permission dialogs.
    for (const permission of permissions) {
      if (await granted(permission)) continue;
      added.push(permission);
      await sh(`pm grant --user 0 ${camera} ${permission}`);
      if (!(await granted(permission)))
        throw Error("Camera permission unavailable");
    }
    await withImageHost(command, boot, async (connect) => {
      const renew = async () => {
        await connect();
        if ((await mode(command)) !== "ready")
          throw Error("Camera test requires phone access");
      };
      await renew();
      await sh(
        `am start -W --user 0 -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n ${camera}/.CameraLauncher`,
        30000,
      );

      await inspect?.();
      // Closing without sending must not queue anything.
      await renew();
      await phase("camera_open");
      await phase("camera_close");
      await expectStatus("idle");

      // Cancelling must withdraw a request that no model has received.
      await renew();
      await phase("camera_open");
      await renew();
      await phase("camera_send");
      await expectStatus("queued");
      await phase("camera_cancel");
      await expectStatus("idle");
      record("Camera request cancelled", { outbox: "idle" });

      const first = await ask(frames[0].number, renew);
      record("Camera answer matched", { photo: 1 });
      await changeFrame();
      await renew();
      await phase("camera_refresh", first);
      // Refreshing alone must not send the new photo.
      await expectStatus("idle");
      await ask(frames[1].number, renew);
      record("Camera answer matched", { photo: 2 });
      await phase("camera_close");

      if ((await gallery()) !== before) throw Error("The camera saved a file");
      await checkLineageShell(command, boot);
      record("Camera questions passed", { photos: 2, gallery: "unchanged" });
    });
    failed = false;
  } finally {
    try {
      await checkLineageShell(command, boot);
      await sh("am force-stop --user 0 " + camera);
      for (const permission of added) {
        await sh(`pm revoke --user 0 ${camera} ${permission}`);
        if (await granted(permission))
          throw Error("Camera permission not restored");
      }
    } catch (error) {
      // Report the first failure.
      if (!failed) throw error;
    }
  }
}
