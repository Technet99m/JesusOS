package org.jesusos.assistant;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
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

    static final class Reply {
        final String text;
        final int notice;
        // Whether the question may have left this app, so "not sent" would be wrong.
        final boolean sent;

        Reply(String text, int notice, boolean sent) {
            this.text = text;
            this.notice = notice;
            this.sent = sent;
        }
    }

    /** A request in progress. */
    interface Call {
        /** Ends it at once. Returns whether the question may already have left this app. */
        boolean stop();
    }

    private int notice;
    private final Context app;
    private final boolean testing;
    // Written under this lock, so a stop either prevents the first byte or knows about it.
    private final Object gate = new Object();
    private volatile boolean stopped, sent;
    private volatile LocalSocket socket;
    private volatile String queued;

    private AskDispatch(Activity source) {
        app = source.getApplicationContext();
        testing = AgentMode.enabled(source);
    }

    /** Whether the camera's photos go to a test host, which also needs phone access to be on. */
    static boolean toHost(Context context) {
        return AgentMode.enabled(context) && AskOutbox.hostConnected(context);
    }

    /** One of the phone's own tasks, without a picture. */
    static Call start(Activity source, String question, Consumer<Reply> callback) {
        return start(source, question, null, "", "", false, callback);
    }

    /**
     * Sends to the destination the screen showed: the test host, or this phone's account. If that
     * isn't where a picture would go now, nothing is sent and this returns null.
     */
    static Call start(
            Activity source,
            String question,
            byte[] jpeg,
            String previous,
            String answer,
            boolean host,
            Consumer<Reply> callback) {
        AskDispatch request = new AskDispatch(source);
        if (!request.active()
                || !source.hasWindowFocus()
                || (jpeg != null && host != toHost(source))) {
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
                                else if (host)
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
                                                            new Reply(
                                                                    request.active()
                                                                            ? message
                                                                            : null,
                                                                    request.notice,
                                                                    request.sent()));
                                            });
                            }
                        },
                        "assistant-request");
        worker.start();
        return () -> {
            LocalSocket connection;
            String key;
            synchronized (request.gate) {
                request.stopped = true;
                connection = request.socket;
                key = request.queued;
            }
            // Withdraw the queued picture before reporting whether a host claimed it.
            if (key != null) forget(key);
            boolean sent = request.sent();
            if (connection != null) {
                // Each fails if the other end has closed, which must not skip the other.
                try {
                    connection.shutdownOutput();
                } catch (IOException ignored) {
                }
                try {
                    connection.shutdownInput();
                } catch (IOException ignored) {
                }
            }
            worker.interrupt();
            return sent;
        };
    }

    private boolean sent() {
        String key = queued;
        return key == null ? sent : AskOutbox.mayHaveLeft(key);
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
        if (!testing) return "Turn on phone access in Settings, under Agents.";
        String question = text.trim().replaceAll("[.!?]+$", "").trim().toLowerCase(Locale.ROOT);
        if (!question.matches("(please )?(turn on|enable) dark (theme|mode)"))
            return "The available Settings task is “Turn on dark theme”.";
        ProviderInfo provider =
                app.getPackageManager().resolveContentProvider(TASKS.getAuthority(), 0);
        if (provider == null
                || !AgentProvider.CONTROLLER.equals(provider.packageName)
                || !AgentProvider.trusted(app)) return "Phone controls are unavailable.";
        boolean lab = (provider.applicationInfo.flags & ApplicationInfo.FLAG_TEST_ONLY) != 0;
        if (lab) {
            ProviderInfo decisions =
                    app.getPackageManager()
                            .resolveContentProvider("org.jesusos.phoneagent.decisions", 0);
            if (decisions == null
                    || !provider.packageName.equals(decisions.packageName)
                    || decisions.applicationInfo.uid != provider.applicationInfo.uid)
                return "Phone controls are unavailable.";
        } else if ((provider.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) == 0) {
            return "Phone controls are unavailable.";
        }
        Bundle args = new Bundle();
        args.putString("task", THEME);
        String id = UUID.randomUUID().toString();
        boolean done = false;
        if (!active()) return null;
        try {
            // Even an uncertain reply must never cause another start.
            if (!"accepted".equals(call("start", id, args)))
                return "Check that Phone Use is enabled in Accessibility settings.";
            long deadline = SystemClock.elapsedRealtime() + 300000;
            String runtime = lab ? null : runOnPhone(id);
            while (active() && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(500);
                if (!active()) break;
                String state = call("status", id, null);
                done =
                        "success".equals(state)
                                || "failed".equals(state)
                                || "cancelled".equals(state);
                String message = PhoneResult.message(state, runtime, lab);
                if (message != null) return message;
            }
            return null;
        } finally {
            if (!done) call("cancel", id, null);
        }
    }

    private String runOnPhone(String id) throws Exception {
        JSONObject request = new JSONObject().put("operation", "phone").put("threadId", id);
        JSONObject reply = exchange(request, 300000);
        return reply.optString("state", reply.optString("error", "unavailable"));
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
            synchronized (gate) {
                if (!active()) return null;
                queued = AskOutbox.submit(app, bitmap, "Aperture", question, previous, answer);
            }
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
        JSONObject reply = exchange(request, 190000);
        switch (reply.optString("error", "")) {
            case "signed_out":
                notice = R.string.camera_ask_sign_in;
                return null;
                // The phone's service refused these before sending anything on.
            case "busy":
                sent = false;
                notice = R.string.camera_ask_busy;
                return null;
            case "invalid":
                sent = false;
                return null;
            default:
                return reply.optString("answer", "");
        }
    }

    private JSONObject exchange(JSONObject request, int timeout) throws Exception {
        try (LocalSocket channel = new LocalSocket()) {
            if (!active()) throw new IOException();
            channel.connect(
                    new LocalSocketAddress(
                            "org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT));
            if (channel.getPeerCredentials().getUid() != 5901 || !active()) throw new IOException();
            channel.setSoTimeout(timeout);
            byte[] line = (request + "\n").getBytes(StandardCharsets.UTF_8);
            synchronized (gate) {
                if (!active()) throw new IOException();
                socket = channel;
                sent = true;
            }
            channel.getOutputStream().write(line);
            return T3Runtime.read(channel.getInputStream());
        } finally {
            socket = null;
        }
    }
}
