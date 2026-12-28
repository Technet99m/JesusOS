import { join } from "node:path";
import { fixturePassed } from "./fixtures";

const cases =
  "access,complete,deny,back,stop,takeover,rotation,half_turn,home,shade,confirm_home,confirm_shade,approved_home,approved_shade,approved_stop,approved_back,notification_stop,draft,lock,confirm_lock,approved_lock";
export async function testPhoneUse(
  dir: string,
  command: (args: string[], ms?: number) => Promise<string>,
  record: (step: string, data?: object) => void,
  installed = false,
) {
  for (const name of [
    ...(installed ? [] : ["TestTarget"]),
    "PhoneUse",
    "PhoneUseTests",
  ]) {
    const result = await command(
      ["install", "-t", join(dir, name + ".apk")],
      60000,
    );
    if (!/^Success$/m.test(result)) throw Error(name + " installation failed");
  }
  const result = await command(
    ["shell", "am instrument -w -r org.jesusos.phoneusetests/.PhoneUseTests"],
    420000,
  );
  const lines = result.split(/\r?\n/);
  if (!fixturePassed(lines, cases)) {
    const stage = result.match(
      /^INSTRUMENTATION_RESULT: failed=([a-z_]{1,40})\r?$/m,
    )?.[1];
    const ended = result.match(
      /^INSTRUMENTATION_RESULT: ended=([a-z]{1,20})\r?$/m,
    )?.[1];
    throw Error(
      "Phone Use test failed at " +
        (stage ?? "unknown stage") +
        " (last result " +
        (ended ?? "unknown") +
        ")",
    );
  }
  record("Phone Use fixture", { passed: cases.split(",") });
}
