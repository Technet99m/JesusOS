package org.jesusos.phoneagent;

import android.content.Context;
import android.media.AudioManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;
import android.os.UserManager;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Lets the local agent runtime read and change ordinary, reversible phone settings. The list is
 * closed. Anything that affects security, privacy, accounts or apps does not belong here, because
 * these changes ask nobody. It runs as long as the process does. One thread answers one request per
 * connection, so changes never overlap.
 */
final class SystemEndpoint extends Thread {
    private static final String NAME = "org.jesusos.system.v1";
    private final Context context;
    private final SystemControls controls;

    SystemEndpoint(Context context) {
        super("system-controls");
        this.context = context;
        controls =
                new SystemControls(
                        context.getSystemService(UserManager.class)::isUserForeground,
                        Map.ofEntries(
                                Map.entry("brightness", new Brightness(context)),
                                Map.entry("adaptive_brightness", new AdaptiveBrightness(context)),
                                Map.entry("screen_timeout", new ScreenTimeout(context)),
                                Map.entry("auto_rotate", new AutoRotate(context)),
                                Map.entry("screen_rotation", new ScreenRotation(context)),
                                volume("media_volume", AudioManager.STREAM_MUSIC),
                                volume("ring_volume", AudioManager.STREAM_RING),
                                volume("notification_volume", AudioManager.STREAM_NOTIFICATION),
                                volume("alarm_volume", AudioManager.STREAM_ALARM),
                                volume("call_volume", AudioManager.STREAM_VOICE_CALL),
                                Map.entry("ringer_mode", new RingerMode(context)),
                                Map.entry("wifi", new Wifi(context)),
                                Map.entry("bluetooth", new Bluetooth(context)),
                                Map.entry("battery_level", Battery.level(context)),
                                Map.entry("battery_saver", Battery.saver(context))));
    }

    private Map.Entry<String, SystemControls.Control> volume(String name, int stream) {
        return Map.entry(name, new Volume(context, stream));
    }

    @Override
    public void run() {
        while (true) {
            try (LocalServerSocket listener = new LocalServerSocket(NAME)) {
                while (true) serve(listener.accept());
            } catch (IOException unavailable) {
                // The name is still in use, or this process is briefly out of descriptors.
                SystemClock.sleep(1000);
            }
        }
    }

    /** True if the runtime gave up, for example because earlier requests took too long. */
    private static boolean gone(LocalSocket peer) {
        try {
            peer.setSoTimeout(1);
            return peer.getInputStream().read() < 0;
        } catch (IOException waiting) {
            return false; // Nothing to read, so the runtime still waits for the answer.
        }
    }

    private void serve(LocalSocket client) {
        try (LocalSocket peer = client) {
            if (!Access.runtime(context, peer)) return;
            peer.setSoTimeout(2000);
            JSONObject request;
            try {
                request = JsonLine.read(peer.getInputStream(), 1024);
            } catch (IOException | JSONException malformed) {
                request = new JSONObject(); // Answered as invalid.
            }
            String reply = controls.answer(request, () -> gone(peer));
            peer.setSoTimeout(2000); // Android limits writes too, and gone() leaves 1 ms.
            OutputStream out = peer.getOutputStream();
            out.write((reply + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException | RuntimeException gone) {
            // The runtime reports a missing reply as an unknown outcome.
        }
    }
}
