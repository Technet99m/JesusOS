import { expect, test } from "bun:test";
import { probeResult, profileResult } from "./wireguard";
import { log, removeAuth, tail } from "./host";
import {
  mkdirSync,
  mkdtempSync,
  readFileSync,
  writeFileSync,
  existsSync,
} from "node:fs";
import { join } from "node:path";
import { tmpdir } from "node:os";

const uid = "10156";
function response(offline = false, removed = false) {
  const values = {
    uid,
    dns_a4: offline ? "DOWN" : "OK",
    dns_a6: offline ? "DOWN" : "OK",
    dns_b4: "OK",
    dns_b6: "OK",
    a4: offline ? "DOWN" : "OK",
    a6: offline ? "DOWN" : "OK",
    b4: "OK",
    b6: "OK",
    dns_b_timeout: 0,
    dns_b_no_route: 0,
    b_timeout: 0,
    b_no_route: 0,
    dns_a_timeout: offline && !removed ? 2 : 0,
    dns_a_no_route: removed ? 2 : 0,
    a_timeout: offline && !removed ? 6 : 0,
    a_no_route: removed ? 6 : 0,
    result: "PASS",
  };
  return [
    ...Object.entries(values).map(
      ([name, value]) => "INSTRUMENTATION_RESULT: " + name + "=" + value,
    ),
    "INSTRUMENTATION_CODE: -1",
  ].join("\r\n");
}
test("distinguish silent packet loss from an unreachable reservation", () => {
  for (const args of [
    [false, false],
    [true, false],
    [true, true],
  ] as const) {
    const result = response(...args);
    expect(
      probeResult(result, uid, args[0] ? "a" : undefined, args[1]).uid,
    ).toBe(uid);
    for (const wrong of [
      result.replace("dns_b6=OK", "dns_b6=DOWN"),
      result.replace(": b6=OK", ": b6=DOWN"),
      result.replace("uid=10156", "uid=1000"),
      result.replace("CODE: -1", "CODE: 0"),
      result.replace(/: a_timeout=\d/, ": a_timeout=5"),
      result.replace(/: dns_a_timeout=\d/, ": dns_a_timeout=1"),
      result.replace(/: a_no_route=\d/, ": a_no_route=1"),
      result.replace(/: dns_a_no_route=\d/, ": dns_a_no_route=1"),
      "INSTRUMENTATION_RESULT: result=FAIL\n" + result,
      "INSTRUMENTATION_FAILED: test\n" + result,
    ])
      expect(() =>
        probeResult(wrong, uid, args[0] ? "a" : undefined, args[1]),
      ).toThrow();
  }
  expect(
    probeResult(
      response().replace(": a_timeout=0", ": a_timeout=2"),
      uid,
      undefined,
      false,
    ).a_timeout,
  ).toBe("2");
  expect(() => probeResult(response(true, false), uid, "a", true)).toThrow();
  expect(() => probeResult(response(true, true), uid, "a", false)).toThrow();
});

test("keep only bounded schema fields and redact host diagnostics", async () => {
  const extra = "INSTRUMENTATION_RESULT: debug=fixture-value\n";
  expect(
    JSON.stringify(probeResult(extra + response(), uid, undefined, false)),
  ).not.toContain("fixture-value");
  const dir = mkdtempSync(join(tmpdir(), "jesus-log-"));
  const path = join(dir, "fixture.log");
  const lines = [
    "PrivateKey",
    "preshared_key",
    "Bearer",
    "ADB public key",
    "secret",
    "authorization",
    "password",
    "cookie",
    "token",
  ].map((k) => k + "=fixture-value");
  log(path, "x".repeat(200000) + "\n" + lines.join("\n") + "\nend");
  const text = readFileSync(path, "utf8");
  expect(text.length).toBeLessThanOrEqual(128 * 1024);
  expect(text.endsWith("end")).toBe(true);
  expect(text).not.toContain("fixture-value");
  const stream = new ReadableStream<Uint8Array>({
    start(c) {
      for (const chunk of ["a", "0123456789", "b"])
        c.enqueue(Buffer.from(chunk));
      c.close();
    },
  });
  const got = await tail(stream, 4);
  expect(got.bytes.toString()).toBe("789b");
  expect(got.truncated).toBe(true);
  mkdirSync(join(dir, ".android"));
  for (const file of [
    ".android/adbkey",
    ".android/adbkey.pub",
    ".emulator_console_auth_token",
  ])
    writeFileSync(join(dir, file), "fixture");
  removeAuth(dir);
  removeAuth(dir);
  expect(existsSync(join(dir, ".android/adbkey"))).toBe(false);
  expect(existsSync(join(dir, ".android/adbkey.pub"))).toBe(false);
  expect(existsSync(join(dir, ".emulator_console_auth_token"))).toBe(false);
  expect(existsSync(path)).toBe(true);
});

test("only accept complete Android Keystore and profile test evidence", () => {
  const output = [
    "INSTRUMENTATION_RESULT: result=PASS",
    "INSTRUMENTATION_RESULT: provider=AndroidOpenSSL",
    "INSTRUMENTATION_RESULT: sdk=37",
    "INSTRUMENTATION_RESULT: hardlink=store_rejected",
    "INSTRUMENTATION_RESULT: passed=imports,identity,collisions,defaults,resolver,reserve,toggle,roundtrip,atrest,binding,tampering,invalid,interrupted,bounds,removal,logs",
    "INSTRUMENTATION_CODE: -1",
  ].join("\r\n");
  const events: object[] = [];
  const record = (_: string, data?: object) => events.push(data!);
  profileResult(output, record);
  expect(events).toHaveLength(1);
  expect(events[0]).toMatchObject({
    provider: "AndroidOpenSSL",
    store: "AndroidKeyStore",
    backend: "fake",
  });
  for (const bad of [
    output.replace("atrest,", ""),
    output.replace("store_rejected", "unknown"),
    output.replace("sdk=37", "sdk=35"),
    output.replace("PASS", "FAIL"),
    output.replace("CODE: -1", "CODE: 0"),
  ])
    expect(() => profileResult(bad, record)).toThrow();
  expect(() =>
    profileResult(
      "sensitive\nINSTRUMENTATION_RESULT: failed=tampering\nINSTRUMENTATION_RESULT: line=117\nINSTRUMENTATION_CODE: 0",
      record,
    ),
  ).toThrow(/^Android profile tests failed at tampering line 117$/);
  expect(events).toHaveLength(1);
});

test("removing the default must block B immediately and leave A healthy", () => {
  const evidence = response()
    .replaceAll(/b([46])=OK/g, "b$1=DOWN")
    .replace("dns_b_no_route=0", "dns_b_no_route=2")
    .replace(": b_no_route=0", ": b_no_route=6");
  const read = (s: string) => probeResult(s, uid, "b", true);
  expect(read(evidence).b_no_route).toBe("6");
  for (const bad of [
    "dns_b_no_route=2",
    "b_no_route=6",
    "a4=OK",
    "dns_a6=OK",
    "dns_b4=DOWN",
    "b6=DOWN",
    "dns_b_timeout=0",
    "b_timeout=0",
  ])
    expect(() => read(evidence.replace(bad, ""))).toThrow();
  expect(() => read(response())).toThrow();
});

test("silent default peer times out on both families while split traffic continues", () => {
  const evidence = response()
    .replaceAll(/b([46])=OK/g, "b$1=DOWN")
    .replace("dns_b_timeout=0", "dns_b_timeout=2")
    .replace(": b_timeout=0", ": b_timeout=6");
  const read = (s: string) => probeResult(s, uid, "b", false);
  expect(read(evidence).b_timeout).toBe("6");
  expect(() => probeResult(evidence, uid, "b", true)).toThrow();
  for (const invalid of [
    "dns_b_timeout=2",
    ": b_timeout=6",
    "dns_b_no_route=0",
    ": b_no_route=0",
    "dns_a_timeout=0",
    ": a_timeout=0",
    "dns_a4=OK",
    ": a6=OK",
    ": b4=DOWN",
    "dns_b6=DOWN",
  ])
    expect(() => read(evidence.replace(invalid, ""))).toThrow();
});
