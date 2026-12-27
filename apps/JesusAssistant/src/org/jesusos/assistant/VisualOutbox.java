package org.jesusos.assistant;

import android.app.KeyguardManager;
import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** One short-lived, memory-only approval. The shell can consume it once, never produce one. */
final class VisualOutbox {
    static final String INSTRUCTION = "Name the colors from left to right.";
    private static String key = "", source, state = "", answer = "", reference = "";
    private static byte[] pixels;
    private static long expires;

    private VisualOutbox() {}

    static synchronized String submit(Bitmap image, String origin) {
        expire();
        if (!("org.lineageos.jelly".equals(origin) || "picker".equals(origin) || "".equals(origin))
                || !state.isEmpty()) return null;
        byte[] data = LabImage.rgb(image);
        if (data == null) return null;
        key = UUID.randomUUID().toString();
        pixels = data;
        state = "queued";
        source = origin;
        expires = SystemClock.elapsedRealtime() + 30000;
        new Handler(Looper.getMainLooper()).postDelayed(VisualOutbox::expire, 30000);
        return key;
    }

    private static synchronized void expire() {
        if (("queued".equals(state) || "claimed".equals(state))
                && SystemClock.elapsedRealtime() >= expires) {
            pixels = null;
            state = "unconfirmed";
        }
    }

    static synchronized String status(String id) {
        expire();
        return key.equals(id) ? state : "unconfirmed";
    }

    static synchronized String reply(String id) {
        return key.equals(id) ? answer : "";
    }

    static synchronized String link(String id) {
        return key.equals(id) ? reference : "";
    }

    static synchronized boolean idle() {
        return state.isEmpty();
    }

    static synchronized String claim(Context context) {
        expire();
        if (!LinkedOutbox.available(context) || !"queued".equals(state)) return null;
        if (!context.getSystemService(PowerManager.class).isInteractive()
                || context.getSystemService(KeyguardManager.class).isKeyguardLocked()) {
            state = "unconfirmed";
            pixels = null;
            return null;
        }
        try {
            Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
            String json =
                    new JSONObject()
                            .put("id", key)
                            .put("source", source)
                            .put("instruction", INSTRUCTION)
                            .put("rgb", encoder.encodeToString(pixels))
                            .toString();
            state = "claimed";
            expires = SystemClock.elapsedRealtime() + 240000;
            return encoder.encodeToString(json.getBytes(StandardCharsets.UTF_8));
        } catch (JSONException impossible) {
            state = "unconfirmed";
            return null;
        } finally {
            pixels = null;
        }
    }

    static synchronized boolean update(Context context, String data) {
        expire();
        if (!LinkedOutbox.available(context)
                || !"claimed".equals(state)
                || data == null
                || data.length() > 4096) return false;
        try {
            JSONObject result =
                    new JSONObject(
                            new String(
                                    Base64.getUrlDecoder().decode(data), StandardCharsets.UTF_8));
            if (result.length() != 4 || !key.equals(result.get("id"))) return false;
            String status = result.getString("status");
            String reply = result.getString("reply");
            String link = result.getString("link");
            if ("completed".equals(status)) {
                if (!link.matches("t3-thread://v2/[0-9a-f-]{36}/[a-zA-Z0-9:_.-]{1,200}")
                        || !reply.matches("[A-Za-z0-9.,:() /_-]{1,512}")) return false;
                reference = link;
                answer = reply;
            } else if (!"unconfirmed".equals(status) || !reply.isEmpty() || !link.isEmpty())
                return false;
            state = status;
            return true;
        } catch (JSONException | IllegalArgumentException rejected) {
            return false;
        }
    }
}
