package org.jesusos.phoneagent;

import android.content.Context;
import android.media.AudioManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Runs the real system.v1 endpoint and its controls on the host, with fakes for Android. */
public final class SystemEndpointTest {
    private static final String LEVEL = Settings.System.SCREEN_BRIGHTNESS;
    private static final String MODE = Settings.System.SCREEN_BRIGHTNESS_MODE;

    /** What the user answers, and what they were asked. */
    private static volatile String refusal;

    private static volatile String asked = "";

    /** The runtime closed its side before the user answered. */
    private static volatile boolean hungUp;

    public static void main(String[] args) throws Exception {
        reset();
        // Another process holds the name at first. The endpoint keeps trying.
        LocalServerSocket taken = new LocalServerSocket("taken");
        SystemClock.meanwhile = SystemEndpointTest::yield;
        SystemEndpoint endpoint = 
                new SystemEndpoint(
                        new Context(),
                        (name, from, to, max) -> {
                            asked = name + " " + from + " " + to + " " + max;
                            return refusal;
                        });
        endpoint.setDaemon(true);
        endpoint.start();
        Thread.sleep(50);
        taken.close();
        for (int i = 0; !listening(); i++) {
            if (i == 500) throw new AssertionError("not listening");
            Thread.sleep(10);
        }
        peer();
        requests();
        gate();
        brightness();
        volume();
        owner();
        System.out.println("System controls endpoint checks passed");
    }

    private static void peer() throws Exception {
        reset();
        Access.trusted = false;
        same("", send(set("media_volume", 9)));
        same(12, AudioManager.volume);
        Access.trusted = true;
        ok(get("media_volume"), "media_volume", 12, 0, 30, "normal");
    }

    private static void requests() throws Exception {
        reset();
        for (String bad :
                new String[] {
                    "",
                    "[]",
                    "{",
                    "{}",
                    "{\"op\":\"get\"}",
                    "{\"op\":\"get\",\"setting\":\"ring_volume\"}",
                    "{\"op\":\"get\",\"setting\":3}",
                    "{\"op\":\"put\",\"setting\":\"brightness\",\"value\":9}",
                    "{\"op\":\"get\",\"setting\":\"brightness\",\"value\":9}",
                    "{\"op\":\"set\",\"setting\":\"brightness\"}",
                    "{\"op\":\"set\",\"setting\":\"brightness\",\"value\":\"9\"}",
                    "{\"op\":\"set\",\"setting\":\"brightness\",\"value\":9.5}",
                    "{\"op\":\"set\",\"setting\":\"brightness\",\"value\":null}",
                    "{\"op\":\"set\",\"setting\":\"brightness\",\"value\":9,\"mode\":\"manual\"}",
                    "{\"op\":\"get\",\"setting\":\"brightness\"} {}",
                    "{\"op\":\"get\",\"setting\":\"brightness\"}" + " ".repeat(1024),
                }) {
            error("invalid", bad);
        }
        same(100, Settings.System.values.get(LEVEL));
        same(12, AudioManager.volume);
    }

    private static void gate() throws Exception {
        reset();
        refusal = "refused";
        error("refused", set("media_volume", 99));
        same("media_volume 12 30 30", asked);
        same(12, AudioManager.volume);
        asked = "";
        // Nothing would change, and reading is free.
        ok(set("media_volume", 12), "media_volume", 12, 0, 30, "normal");
        ok(get("media_volume"), "media_volume", 12, 0, 30, "normal");
        same("", asked);
        refusal = null;
        hungUp = true;
        error("unanswered", set("media_volume", 9));
        same(12, AudioManager.volume);
        hungUp = false;
        ok(set("media_volume", 5), "media_volume", 5, 0, 30, "normal");
    }

    private static void brightness() throws Exception {
        reset();
        ok(get("brightness"), "brightness", 100, 1, 255, "manual");
        ok(set("brightness", 180), "brightness", 180, 1, 255, "manual");
        ok(set("brightness", 180), "brightness", 180, 1, 255, "manual");
        ok(set("brightness", 0), "brightness", 1, 1, 255, "manual");
        ok(set("brightness", 9000000000L), "brightness", 255, 1, 255, "manual");

        // Adaptive brightness stays on and can move the value again. The reply has the new one.
        reset();
        Settings.System.values.put(MODE, 1);
        ok(set("brightness", 200), "brightness", 200, 1, 255, "adaptive");
        SystemClock.meanwhile = () -> Settings.System.values.put(LEVEL, 190);
        ok(set("brightness", 210), "brightness", 190, 1, 255, "adaptive");
        same(1, Settings.System.values.get(MODE));

        // Android put the old value back.
        reset();
        SystemClock.meanwhile = () -> Settings.System.values.put(LEVEL, 100);
        error("unverified", set("brightness", 50));
        SystemClock.meanwhile = () -> Settings.System.values.remove(LEVEL);
        error("unverified", set("brightness", 50));
        error("unavailable", get("brightness"));
        error("unavailable", set("brightness", 50));

        reset();
        Settings.System.granted = false;
        error("denied", set("brightness", 50));
        ok(get("brightness"), "brightness", 100, 1, 255, "manual");
        Settings.System.granted = true;
        Settings.System.revokedLate = true;
        error("denied", set("brightness", 50));
        Settings.System.revokedLate = false;
        UserManager.restriction = UserManager.DISALLOW_CONFIG_BRIGHTNESS;
        error("denied", set("brightness", 50));
        ok(set("media_volume", 5), "media_volume", 5, 0, 30, "normal");
        same(100, Settings.System.values.get(LEVEL));
    }

    private static void volume() throws Exception {
        reset();
        ok(set("media_volume", 7), "media_volume", 7, 0, 30, "normal");
        ok(set("media_volume", 99), "media_volume", 30, 0, 30, "normal");
        ok(set("media_volume", -1), "media_volume", 0, 0, 30, "muted");
        ok(set("media_volume", 4), "media_volume", 4, 0, 30, "normal");
        AudioManager.limit = 20; // For example, Android's hearing protection.
        ok(set("media_volume", 25), "media_volume", 20, 0, 30, "normal");

        reset();
        AudioManager.background = true;
        error("unverified", set("media_volume", 7));
        ok(set("media_volume", 12), "media_volume", 12, 0, 30, "normal");

        reset();
        UserManager.restriction = UserManager.DISALLOW_ADJUST_VOLUME;
        error("denied", set("media_volume", 7));
        reset();
        AudioManager.fixed = true;
        ok(get("media_volume"), "media_volume", 12, 0, 30, "fixed");
        error("fixed", set("media_volume", 7));
        same(12, AudioManager.volume);
    }

    private static void owner() throws Exception {
        reset();
        UserManager.foreground = false;
        error("locked", get("brightness"));
        error("locked", set("media_volume", 7));
        same(12, AudioManager.volume);
    }

    private static void reset() {
        Access.trusted = true;
        UserManager.foreground = true;
        UserManager.restriction = null;
        SystemClock.meanwhile = () -> {};
        Settings.System.granted = true;
        Settings.System.revokedLate = false;
        Settings.System.values.put(LEVEL, 100);
        Settings.System.values.put(MODE, 0);
        AudioManager.volume = 12;
        AudioManager.limit = 30;
        AudioManager.muted = AudioManager.fixed = AudioManager.background = false;
    }

    private static void yield() {
        try {
            Thread.sleep(5);
        } catch (InterruptedException interrupted) {
            throw new AssertionError(interrupted);
        }
    }

    /** True once the endpoint owns the name, which refuses a second listener. */
    private static boolean listening() {
        try {
            new LocalServerSocket("probe").close();
            return false;
        } catch (IOException inUse) {
            return true;
        }
    }

    private static String get(String setting) {
        return "{\"op\":\"get\",\"setting\":\"" + setting + "\"}";
    }

    private static String set(String setting, long value) {
        return "{\"op\":\"set\",\"setting\":\"" + setting + "\",\"value\":" + value + "}";
    }

    private static void ok(String request, String setting, int value, int min, int max, String mode)
            throws Exception {
        JSONObject reply = line(request);
        same(6, reply.length());
        same(true, reply.get("ok"));
        same(setting, reply.get("setting"));
        same(value, reply.get("value"));
        same(min, reply.get("min"));
        same(max, reply.get("max"));
        same(mode, reply.get("mode"));
    }

    private static void error(String code, String request) throws Exception {
        JSONObject reply = line(request);
        same(2, reply.length());
        same(false, reply.get("ok"));
        same(code, reply.get("error"));
    }

    private static JSONObject line(String request) throws Exception {
        String reply = send(request);
        if (reply.indexOf('\n') != reply.length() - 1) throw new AssertionError(reply);
        return new JSONObject(reply);
    }

    /** Everything the endpoint wrote before it closed the connection. */
    private static String send(String request) throws Exception {
        CompletableFuture<String> reply = new CompletableFuture<>();
        ByteArrayOutputStream out =
                new ByteArrayOutputStream() {
                    @Override
                    public void close() {
                        reply.complete(new String(toByteArray(), StandardCharsets.UTF_8));
                    }
                };
        byte[] bytes = (request + "\n").getBytes(StandardCharsets.UTF_8);
        LocalServerSocket.connect(
                new LocalSocket(
                        new InputStream() {
                            private int at;

                            @Override
                            public int read() throws IOException {
                                if (at < bytes.length) return bytes[at++] & 0xff;
                                if (!hungUp) throw new IOException("Try again");
                                return -1;
                            }
                        },
                        out));
        return reply.get(5, TimeUnit.SECONDS);
    }

    private static void same(Object expected, Object actual) {
        if (!expected.equals(actual))
            throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
