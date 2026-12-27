package org.jesusos.assistant;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.ProviderInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserManager;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import org.json.JSONObject;

/** One user submission. Never moves a question to another destination on failure. */
final class AskDispatch {
    private static final Uri TASKS = Uri.parse("content://org.jesusos.phoneagent.tasks");
    private static final String THEME = "Turn on dark theme";
    private final Context app;
    private final boolean testing;
    private volatile boolean stopped;
    private volatile LocalSocket socket;
    private volatile String queued;

    private AskDispatch(Activity source) {
        app = source.getApplicationContext();
        testing = AgentMode.enabled(source);
    }

    static Runnable start(
            Activity source, String question, byte[] jpeg, Consumer<String> callback) {
        return start(source, question, jpeg, "", "", callback);
    }

    static Runnable start(
            Activity source,
            String question,
            byte[] jpeg,
            String previous,
            String answer,
            Consumer<String> callback) {
        AskDispatch request = new AskDispatch(source);
        if (!request.active() || !source.hasWindowFocus()) {
            if (jpeg != null) Arrays.fill(jpeg, (byte) 0);
            return null;
        }
        Thread worker =
                new Thread(
                        () -> {
                            String reply = null;
                            try {
                                if (!request.active()) return;
                                if (jpeg == null) reply = request.task(question);
                                else if (request.testing)
                                    reply = request.lab(question, jpeg, previous, answer);
                                else reply = request.camera(question, jpeg, previous, answer);
                            } catch (Exception ignored) {
                                // Do not expose a controller exception, a frame, or user text.
                            } finally {
                                if (jpeg != null) Arrays.fill(jpeg, (byte) 0);
                                String message = reply;
                                if (!request.stopped)
                                    source.runOnUiThread(
                                            () -> {
                                                if (!request.stopped)
                                                    callback.accept(
                                                            request.active() ? message : null);
                                            });
                            }
                        },
                        "assistant-request");
        worker.start();
        return () -> {
            request.stopped = true;
            String key = request.queued;
            if (key != null) forget(key);
            LocalSocket connection = request.socket;
            if (connection != null)
                try {
                    connection.shutdownInput();
                } catch (IOException ignored) {
                }
            worker.interrupt();
        };
    }

    private boolean active() {
        return !stopped
                && AgentMode.supported(app)
                && AskOutbox.usable(app)
                && app.getSystemService(UserManager.class).isUserForeground()
                && !app.getSystemService(KeyguardManager.class).isDeviceLocked()
                && testing == AgentMode.enabled(app);
    }

    private String task(String text) throws Exception {
        if (!testing) return "Turn on Agent testing mode to use phone controls.";
        String question = text.trim().replaceAll("[.!?]+$", "").trim().toLowerCase(Locale.ROOT);
        if (!question.matches("(please )?(turn on|enable) dark (theme|mode)"))
            return "The available Settings task is “Turn on dark theme”.";
        ProviderInfo provider =
                app.getPackageManager().resolveContentProvider(TASKS.getAuthority(), 0);
        if (provider == null
                || !AgentProvider.CONTROLLER.equals(provider.packageName)
                || !AgentProvider.trusted(app)) return "Phone controls are unavailable.";
        Bundle args = new Bundle();
        args.putString("task", THEME);
        String id = UUID.randomUUID().toString();
        boolean done = false;
        if (!active()) return null;
        try {
            // Even an uncertain reply must never cause another start.
            if (!"accepted".equals(call("start", id, args)))
                return "Phone controls could not start.";
            long deadline = SystemClock.elapsedRealtime() + 300000;
            while (active() && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(500);
                if (!active()) break;
                String state = call("status", id, null);
                if ("running".equals(state)) continue;
                done =
                        "success".equals(state)
                                || "failed".equals(state)
                                || "cancelled".equals(state);
                if ("success".equals(state)) return "Dark theme is on.";
                return "cancelled".equals(state) ? "Stopped." : "Could not verify dark theme.";
            }
            return null;
        } finally {
            if (!done) call("cancel", id, null);
        }
    }

    private String call(String op, String id, Bundle args) {
        Bundle response = app.getContentResolver().call(TASKS, op, id, args);
        return response == null ? null : response.getString("state");
    }

    private String lab(String question, byte[] jpeg, String previous, String answer)
            throws InterruptedException {
        Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (bitmap == null) return null;
        try {
            if (!active()) return null;
            queued = AskOutbox.submit(app, bitmap, "Aperture", question, previous, answer);
        } finally {
            bitmap.recycle();
        }
        if (queued == null) return null;
        try {
            while (active()) {
                String status = AskOutbox.status(queued);
                if (AskOutbox.COMPLETED.equals(status)) return AskOutbox.reply(queued);
                if (!AskOutbox.CLAIMED.equals(status) && !AskOutbox.QUEUED.equals(status)) break;
                Thread.sleep(180);
            }
            return null;
        } finally {
            forget(queued);
        }
    }

    private static void forget(String id) {
        AskOutbox.cancel(id);
        AskOutbox.stop(id);
        AskOutbox.forgetAnswer(id);
    }

    private static String followUp(String question, String previous, String answer)
            throws Exception {
        for (; ; ) {
            String combined =
                    new JSONObject()
                            .put("question", question)
                            .put("previousQuestion", previous)
                            .put("previousAnswer", answer)
                            .toString();
            if (combined.getBytes(StandardCharsets.UTF_8).length <= 16000) return combined;
            if (answer.isEmpty()) throw new IOException();
            answer =
                    answer.substring(
                            0,
                            answer.offsetByCodePoints(
                                    0,
                                    Math.max(0, answer.codePointCount(0, answer.length()) - 256)));
        }
    }

    private String camera(String question, byte[] jpeg, String previous, String answer)
            throws Exception {
        if (!previous.isEmpty()) question = followUp(question, previous, answer);
        JSONObject request =
                new JSONObject()
                        .put("operation", "vision")
                        .put("question", question)
                        .put("frame", Base64.encodeToString(jpeg, Base64.NO_WRAP));
        try (LocalSocket channel = new LocalSocket()) {
            socket = channel;
            if (!active()) return null;
            channel.connect(
                    new LocalSocketAddress(
                            "org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT));
            if (channel.getPeerCredentials().getUid() != 5901 || !active()) return null;
            channel.setSoTimeout(190000);
            channel.getOutputStream().write((request + "\n").getBytes(StandardCharsets.UTF_8));
            JSONObject reply = T3Runtime.read(channel.getInputStream());
            if ("signed_out".equals(reply.optString("error")))
                return "Open T3 Code and sign in to ask about the camera.";
            return reply.optString("answer", "");
        } finally {
            socket = null;
        }
    }
}
