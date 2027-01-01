import { expect, test } from "bun:test";
import { phoneAgent, setupDarkThemeLab } from "./phone-agent";
import { setupPhoneGuest } from "./phone-guest";

const identity =
  "boot 2000 0 Enforcing 1 userdebug lineage_sdk_phone_x86_64 24.0 1";
const builtIn =
  "package:/product/app/JesusPhoneAgent/JesusPhoneAgent.apk=org.jesusos.phoneagent";

function guest(packages: string, install = "Success") {
  const calls: string[] = [];
  const command = async (args: string[]) => {
    const line = args.join(" ");
    calls.push(line);
    if (line.includes("boot_id")) return identity;
    if (line.includes("pm list packages -f")) return packages;
    if (line.includes("list packages -U"))
      return "package:org.jesusos.phoneagent uid:10123";
    if (line.includes(" get ")) return "null";
    return args[0] === "install" ? install : "";
  };
  return { calls, command };
}
const setups = {
  setupPhoneGuest: (command: any) => setupPhoneGuest("/kit", "boot", command),
  setupDarkThemeLab: (command: any) =>
    setupDarkThemeLab("/kit", "boot", command, () => {}),
  phoneAgent: (command: any) => phoneAgent("/kit", "boot", command, () => {}),
};

for (const [name, setup] of Object.entries(setups)) {
  test(
    name + " explains a built-in controller and changes nothing",
    async () => {
      const { calls, command } = guest(builtIn);
      await expect(setup(command)).rejects.toThrow(
        "already installed at /product/app/JesusPhoneAgent/JesusPhoneAgent.apk, and Android does not replace it. Use a fresh guest with an image without preinstalled Phone Use",
      );
      expect(calls).toHaveLength(2);
    },
  );

  test(name + " still installs its kit on a clean image", async () => {
    // Another package with the same prefix is not the controller.
    const { calls, command } = guest(
      "package:/data/app/x==/base.apk=org.jesusos.phoneagenttests",
      "Failure",
    );
    await expect(setup(command)).rejects.toThrow("install failed");
    expect(calls.at(-1)).toMatch(/^install .*\/kit\/\w+\.apk$/);
  });
}

test("a clean guest gets the sideloaded controller and its settings back", async () => {
  const { calls, command } = guest("");
  const { uid, restore } = await setupPhoneGuest("/kit", "boot", command);
  expect(uid).toBe("10123");
  expect(calls).toContain("install -r -t --user 0 /kit/PhoneAgent.apk");
  await restore();
  expect(calls.slice(-2)).toEqual([
    "shell settings --user 0 delete secure enabled_accessibility_services",
    "shell settings --user 0 delete secure accessibility_enabled",
  ]);
});
