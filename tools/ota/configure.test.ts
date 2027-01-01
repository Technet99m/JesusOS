import { expect, test } from "bun:test";
import {
  mkdtempSync,
  mkdirSync,
  writeFileSync,
  readFileSync,
  rmSync,
} from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";

test("configures only Updater, supports repeat builds and refuses a silent channel or host change", () => {
  const dir = mkdtempSync(join(tmpdir(), "updater-"));
  try {
    const config = join(dir, "config");
    mkdirSync(config, { mode: 0o700 });
    const host = join(config, "host");
    writeFileSync(host, "10.0.0.1\n", { mode: 0o600 });
    const cert = Bun.spawnSync([
      "openssl",
      "req",
      "-x509",
      "-newkey",
      "rsa:2048",
      "-nodes",
      "-subj",
      "/CN=Test",
      "-addext",
      "basicConstraints=critical,CA:TRUE",
      "-keyout",
      "/dev/null",
    ]);
    expect(cert.exitCode).toBe(0);
    writeFileSync(join(config, "ca.pem"), cert.stdout, { mode: 0o600 });
    const root = join(dir, "packages/apps/Updater/app/src/main");
    const data = join(root, "java/org/lineageos/updater/data");
    mkdirSync(data, { recursive: true });
    mkdirSync(join(root, "res/values"), { recursive: true });
    const strings = join(root, "res/values/strings.xml");
    const manifest = join(root, "AndroidManifest.xml");
    const repository = join(data, "UpdatesRepository.kt");
    const defaults = join(
      root,
      "../../default-permissions_org.lineageos.updater.xml",
    );
    writeFileSync(
      defaults,
      '<permission name="android.permission.POST_NOTIFICATIONS" fixed="false"/>',
    );
    writeFileSync(
      manifest,
      '<uses-permission android:name="android.permission.INTERNET" /><application android:usesCleartextTraffic="false"/>',
    );
    writeFileSync(
      strings,
      "https://download.lineageos.org/api/v2/devices/{device}/builds",
    );
    writeFileSync(
      repository,
      "if (localUpdates.isNotEmpty() && networkUpdates.any { it.downloadId !in localUpdates })",
    );
    const configure = (channel: string) =>
      Bun.spawnSync(
        [
          "python3",
          "-IB",
          join(import.meta.dir, "configure.py"),
          config,
          channel,
        ],
        { cwd: dir },
      ).exitCode;
    expect(configure("experimental")).toBe(0);
    expect(configure("experimental")).toBe(0);
    expect(
      readFileSync(manifest, "utf8").match(/ACCESS_LOCAL_NETWORK/g),
    ).toHaveLength(1);
    expect(readFileSync(defaults, "utf8")).toContain(
      '<permission name="android.permission.ACCESS_LOCAL_NETWORK" fixed="false"/>',
    );
    expect(readFileSync(strings, "utf8")).toBe(
      "https://10.0.0.1:8443/experimental/{device}/{type}/{incr}",
    );
    expect(
      readFileSync(manifest, "utf8").match(/networkSecurityConfig/g),
    ).toHaveLength(1);
    expect(
      readFileSync(join(root, "res/xml/jesusos_ota.xml"), "utf8"),
    ).toContain('<domain includeSubdomains="false">10.0.0.1</domain>');
    expect(readFileSync(join(root, "res/raw/jesusos_ota.pem"))).toEqual(
      cert.stdout,
    );
    expect(readFileSync(repository, "utf8")).toBe(
      "if (networkUpdates.any { it.downloadId !in localUpdates })",
    );
    expect(configure("stable")).toBe(1);
    writeFileSync(host, "192.168.1.1");
    expect(configure("experimental")).toBe(1);
    expect(readFileSync(strings, "utf8")).toContain("10.0.0.1");
  } finally {
    rmSync(dir, { recursive: true });
  }
});
