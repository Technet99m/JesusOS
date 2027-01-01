package org.jesusos.phoneagent;

import android.content.Context;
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
 * Lets the local agent runtime read and change media volume and brightness. It runs as long as the
 * process does. One thread answers one request per connection, so changes never overlap.
 */
final class SystemEndpoint extends Thread {
    private static final String NAME = "org.jesusos.system.v1";
    private final Context context;
    private final SystemControls controls;
    private LocalSocket client; // Only this thread uses it.

    SystemEndpoint(Context context, SystemControls.Gate gate) {
        super("system-controls");
        this.context = context;
        controls =
                new SystemControls(
                        context.getSystemService(UserManager.class)::isUserForeground,
                        (name, from, to, max) -> {
                            String refusal = gate.refusal(name, from, to, max);
                            // The chat may have been stopped while the user decided.
                            return refusal == null && gone() ? "unanswered" : refusal;
                        },
                        Map.of(
                                "brightness", new Brightness(context),
                                "media_volume", new MediaVolume(context)));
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

    private boolean gone() {
        try {
            client.setSoTimeout(1);
            return client.getInputStream().read() < 0;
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
            this.client = peer;
            OutputStream out = peer.getOutputStream();
            out.write((controls.answer(request) + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (IOException | RuntimeException gone) {
            // The runtime reports a missing reply as an unknown outcome.
        }
    }
}
