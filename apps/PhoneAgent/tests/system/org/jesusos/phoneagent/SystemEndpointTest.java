package org.jesusos.phoneagent;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.media.AudioManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.net.wifi.WifiManager;
import android.os.Radios;
import android.os.State;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.json.JSONObject;

/** Runs the real system.v1 endpoint and its controls on the host, with fakes for Android. */
public final class SystemEndpointTest {
    private static final String LEVEL = Settings.System.SCREEN_BRIGHTNESS;
    private static final String MODE = Settings.System.SCREEN_BRIGHTNESS_MODE;

    /** The runtime closed its side after it sent the request. */
    private static volatile boolean hungUp;

    public static void main(String[] args) throws Exception {
        reset();
        // Another process holds the name at first. The endpoint keeps trying.
        LocalServerSocket taken = new LocalServerSocket("taken");
        SystemClock.meanwhile = SystemEndpointTest::yield;
        SystemEndpoint endpoint = new SystemEndpoint(new Context());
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
        brightness();
        volume();
        ringer();
        display();
        wifi();
        bluetooth();
        battery();
        owner();
        hungUp();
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
                    "{\"op\":\"get\",\"setting\":\"airplane_mode\"}",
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

    private static void ringer() throws Exception {
        reset();
        ok(get("ring_volume"), "ring_volume", 5, 0, 7, "normal");
        ok(set("alarm_volume", 0), "alarm_volume", 1, 1, 7, "normal");
        ok(set("call_volume", 6), "call_volume", 6, 1, 7, "normal");
        ok(set("notification_volume", 2), "notification_volume", 2, 0, 7, "normal");
        same(12, AudioManager.volume);
        ok(set("ringer_mode", 1), "ringer_mode", 1, 0, 2, "vibrate");
        ok(get("ring_volume"), "ring_volume", 0, 0, 7, "muted");
        error("ringer", set("notification_volume", 3));
        // Raising the ring volume ends vibrate, and zero starts it, as with the volume keys.
        ok(set("ring_volume", 3), "ring_volume", 3, 0, 7, "normal");
        ok(get("ringer_mode"), "ringer_mode", 2, 0, 2, "normal");
        ok(set("ring_volume", 0), "ring_volume", 0, 0, 7, "muted");
        ok(get("ringer_mode"), "ringer_mode", 1, 0, 2, "vibrate");

        // Do Not Disturb can mute alarms, and then ignores a new volume.
        AudioManager.alarmsOff = true;
        ok(get("alarm_volume"), "alarm_volume", 0, 1, 7, "muted");
        error("unverified", set("alarm_volume", 4));
        AudioManager.alarmsOff = false;
        ok(get("alarm_volume"), "alarm_volume", 1, 1, 7, "normal");
        ok(set("alarm_volume", 0), "alarm_volume", 1, 1, 7, "normal");

        // Silent mode needs Do Not Disturb access, in both directions.
        error("needs_consent", set("ringer_mode", 0));
        same(1, AudioManager.ringer);
        AudioManager.ringer = 0;
        ok(get("ringer_mode"), "ringer_mode", 0, 0, 2, "silent");
        error("needs_consent", set("ringer_mode", 2));
        error("needs_consent", set("ring_volume", 3));
        error("ringer", set("notification_volume", 3));
        ok(set("media_volume", 3), "media_volume", 3, 0, 30, "normal");
        same(0, AudioManager.ringer);
        State.put("policy_access", 1);
        ok(set("ringer_mode", 2), "ringer_mode", 2, 0, 2, "normal");
        ok(set("ringer_mode", 0), "ringer_mode", 0, 0, 2, "silent");

        reset();
        State.put("vibrator", 0);
        error("unsupported", set("ringer_mode", 1));
        AudioManager.background = true;
        AudioManager.ringer = 1;
        error("unverified", set("ringer_mode", 2));
        UserManager.restriction = UserManager.DISALLOW_ADJUST_VOLUME;
        error("denied", set("ringer_mode", 2));
        error("denied", set("alarm_volume", 2));
    }

    private static void display() throws Exception {
        reset();
        ok(get("screen_timeout"), "screen_timeout", 60, 15, 1800, "normal");
        ok(set("screen_timeout", 300), "screen_timeout", 300, 15, 1800, "normal");
        same(300_000, Settings.System.values.get(Settings.System.SCREEN_OFF_TIMEOUT));
        ok(set("screen_timeout", 0), "screen_timeout", 15, 15, 1800, "normal");
        ok(set("screen_timeout", 999999), "screen_timeout", 1800, 15, 1800, "normal");
        // A value from elsewhere is reported as it is, and is no reason to fail.
        Settings.System.values.put(Settings.System.SCREEN_OFF_TIMEOUT, Integer.MAX_VALUE);
        ok(get("screen_timeout"), "screen_timeout", 2147483, 15, 1800, "custom");
        // It does not widen what can be set.
        ok(set("screen_timeout", 999999), "screen_timeout", 1800, 15, 1800, "normal");
        Settings.System.values.put(Settings.System.SCREEN_OFF_TIMEOUT, 5_000);
        ok(get("screen_timeout"), "screen_timeout", 5, 15, 1800, "custom");
        ok(set("screen_timeout", 5), "screen_timeout", 15, 15, 1800, "normal");
        ok(set("screen_timeout", 60), "screen_timeout", 60, 15, 1800, "normal");
        UserManager.restriction = UserManager.DISALLOW_CONFIG_SCREEN_TIMEOUT;
        error("denied", set("screen_timeout", 120));

        reset();
        ok(get("adaptive_brightness"), "adaptive_brightness", 0, 0, 1, "off");
        ok(set("adaptive_brightness", 1), "adaptive_brightness", 1, 0, 1, "on");
        ok(get("brightness"), "brightness", 100, 1, 255, "adaptive");
        ok(set("adaptive_brightness", 0), "adaptive_brightness", 0, 0, 1, "off");
        State.put("light_sensor", 0);
        error("unsupported", get("adaptive_brightness"));
        error("unsupported", set("adaptive_brightness", 1));

        // Turning auto-rotate off keeps the picture where it is, not where it was once locked.
        reset();
        ok(get("screen_rotation"), "screen_rotation", 3, 0, 3, "automatic");
        error("automatic", set("screen_rotation", 1));
        State.put("display_rotation", 1);
        ok(set("auto_rotate", 0), "auto_rotate", 0, 0, 1, "off");
        ok(get("screen_rotation"), "screen_rotation", 1, 0, 3, "locked");
        ok(set("screen_rotation", 2), "screen_rotation", 2, 0, 3, "locked");
        ok(set("auto_rotate", 0), "auto_rotate", 0, 0, 1, "off");
        ok(get("screen_rotation"), "screen_rotation", 2, 0, 3, "locked");
        ok(set("auto_rotate", 1), "auto_rotate", 1, 0, 1, "on");
        Settings.System.granted = false;
        for (String name : new String[] {"auto_rotate", "screen_timeout", "adaptive_brightness"})
            error("denied", set(name, 0));
        State.put("accelerometer", 0);
        error("unsupported", get("auto_rotate"));

        // A new phone has no stored rotation, and Android then uses the natural one.
        reset();
        Settings.System.values.remove(Settings.System.USER_ROTATION);
        ok(get("screen_rotation"), "screen_rotation", 0, 0, 3, "automatic");
        Settings.System.values.put(Settings.System.ACCELEROMETER_ROTATION, 0);
        ok(get("screen_rotation"), "screen_rotation", 0, 0, 3, "locked");
        ok(set("screen_rotation", 1), "screen_rotation", 1, 0, 3, "locked");
        // Any other value that Android would not use is still an error.
        Settings.System.values.put(Settings.System.USER_ROTATION, 4);
        error("unavailable", get("screen_rotation"));
    }

    private static void wifi() throws Exception {
        reset();
        ok(get("wifi"), "wifi", 1, 0, 1, "on");
        ok(set("wifi", 1), "wifi", 1, 0, 1, "on");
        same(0, Radios.changes);
        ok(set("wifi", 0), "wifi", 0, 0, 1, "off");
        ok(set("wifi", 1), "wifi", 1, 0, 1, "on");
        same(2, Radios.changes);
        slow("wifi");

        reset();
        State.put("airplane_mode_on", 1);
        error("airplane", set("wifi", 0));
        reset();
        UserManager.restriction = UserManager.DISALLOW_CHANGE_WIFI_STATE;
        error("denied", set("wifi", 0));
        same(0, Radios.changes);
        reset();
        State.put("wifi", WifiManager.WIFI_STATE_UNKNOWN);
        error("unavailable", get("wifi"));
        error("unavailable", set("wifi", 1));
    }

    private static void bluetooth() throws Exception {
        reset();
        ok(get("bluetooth"), "bluetooth", 1, 0, 1, "on");
        ok(set("bluetooth", 0), "bluetooth", 0, 0, 1, "off");
        ok(set("bluetooth", 1), "bluetooth", 1, 0, 1, "on");
        slow("bluetooth");

        // Reading works without the Nearby devices permission. Changing it does not.
        reset();
        State.put("bluetooth_connect", 0);
        ok(get("bluetooth"), "bluetooth", 1, 0, 1, "on");
        error("needs_consent", set("bluetooth", 0));
        for (String policy :
                new String[] {
                    UserManager.DISALLOW_BLUETOOTH, UserManager.DISALLOW_CONFIG_BLUETOOTH
                }) {
            reset();
            UserManager.restriction = policy;
            error("denied", set("bluetooth", 0));
        }
        same(0, Radios.changes);
        State.put("bluetooth_present", 0);
        error("unsupported", get("bluetooth"));
        error("unsupported", set("bluetooth", 1));
    }

    /** What both radios do if Android needs longer, refuses, or does nothing. */
    private static void slow(String radio) throws Exception {
        reset();
        State.put("radio_polls", 1000);
        ok(set(radio, 0), radio, 1, 0, 1, "turning_off");
        ok(get(radio), radio, 1, 0, 1, "turning_off");
        Radios.finish(radio);
        ok(get(radio), radio, 0, 0, 1, "off");
        ok(set(radio, 1), radio, 0, 0, 1, "turning_on");
        reset();
        State.put("radio_refuses", 1);
        error("refused", set(radio, 0));
        reset();
        State.put("radio_ignores", 1);
        error("unverified", set(radio, 0));
        ok(get(radio), radio, 1, 0, 1, "on");
    }

    private static void battery() throws Exception {
        reset();
        ok(get("battery_level"), "battery_level", 64, 0, 100, "discharging");
        State.put("charging", 1);
        ok(get("battery_level"), "battery_level", 64, 0, 100, "charging");
        ok(get("battery_saver"), "battery_saver", 0, 0, 1, "off");
        error("read_only", set("battery_saver", 1));
        error("read_only", set("battery_level", 100));
        State.put("battery", Integer.MIN_VALUE); // Android's answer if it does not know.
        error("unavailable", get("battery_level"));
    }

    /** A call that ended while it waited for others must not take effect later. */
    private static void hungUp() throws Exception {
        reset();
        hungUp = true;
        error("cancelled", set("media_volume", 7));
        error("cancelled", set("wifi", 0));
        same(12, AudioManager.volume);
        same(0, Radios.changes);
        hungUp = false;
    }

    private static void owner() throws Exception {
        reset();
        UserManager.foreground = false;
        error("locked", get("brightness"));
        error("locked", set("media_volume", 7));
        error("locked", set("wifi", 0));
        error("locked", set("bluetooth", 0));
        same(0, Radios.changes);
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
        AudioManager.alarmsOff = false;
        AudioManager.ringer = 2;
        Arrays.fill(AudioManager.levels, 5);
        Settings.System.values.put(Settings.System.SCREEN_OFF_TIMEOUT, 60_000);
        Settings.System.values.put(Settings.System.ACCELEROMETER_ROTATION, 1);
        Settings.System.values.put(Settings.System.USER_ROTATION, 3);
        Radios.changes = 0;
        State.put("wifi", WifiManager.WIFI_STATE_ENABLED);
        State.put("bluetooth", BluetoothAdapter.STATE_ON);
        for (String none :
                new String[] {
                    "airplane_mode_on",
                    "policy_access",
                    "charging",
                    "power_save",
                    "display_rotation",
                    "radio_refuses",
                    "radio_ignores",
                }) State.put(none, 0);
        for (String present :
                new String[] {
                    "bluetooth_connect",
                    "bluetooth_present",
                    "light_sensor",
                    "accelerometer",
                    "vibrator",
                }) State.put(present, 1);
        State.put("radio_polls", 3);
        State.put("battery", 64);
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
        LocalSocket[] socket = new LocalSocket[1];
        ByteArrayOutputStream out =
                new ByteArrayOutputStream() {
                    @Override
                    public void write(byte[] bytes) throws IOException {
                        // The probe for a closed connection must not leave its 1 ms for the reply.
                        if (socket[0].timeout < 2000) throw new IOException("Try again");
                        super.write(bytes);
                    }

                    @Override
                    public void close() {
                        reply.complete(new String(toByteArray(), StandardCharsets.UTF_8));
                    }
                };
        byte[] bytes = (request + "\n").getBytes(StandardCharsets.UTF_8);
        socket[0] =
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
                        out);
        LocalServerSocket.connect(socket[0]);
        return reply.get(5, TimeUnit.SECONDS);
    }

    private static void same(Object expected, Object actual) {
        if (!expected.equals(actual))
            throw new AssertionError("expected " + expected + ", got " + actual);
    }
}
