package org.jesusos.assistant;

import android.content.Context;
import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One live reply at a time, over its own connection to the phone's T3 service. Every snapshot is
 * complete, so a slow screen may skip some, but never the last one. The service reconnects to T3
 * itself. A message is written at most once here, because a repeated one could run twice.
 *
 * <p>Main thread only, and the listener is called there too.
 */
final class ReplyStream {
    private static final int OWNER = 5901;
    private static final LocalSocketAddress SERVICE =
            new LocalSocketAddress("org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT);
    private static final byte[] CANCEL =
            "{\"operation\":\"cancel\"}\n".getBytes(StandardCharsets.UTF_8);
    // The service refuses a longer request line, including its newline.
    private static final int MAX_REQUEST = 480 * 1024;
    private static final int MAX_SNAPSHOT = 480 * 1024;
    // The service may still be starting.
    private static final int CONNECT_MS = 105_000;
    private static final int RETRY_MS = 400;
    // Later snapshots have no deadline. A run can stay silent for as long as it works.
    private static final int FIRST_REPLY_MS = 210_000;
    private static final List<String> FINAL = List.of("complete", "interrupted", "failed");
    private static final List<String> RUNNING = List.of("queued", "working", "waiting");

    private final Context app;
    private final Consumer<JSONObject> listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Call call;
    private boolean closed;
    private String environment = "", thread = "";

    ReplyStream(Context context, Consumer<JSONObject> listener) {
        app = context.getApplicationContext();
        this.listener = listener;
    }

    /** Sends a message, in a new thread if {@code threadId} is empty, and follows its reply. */
    void start(JSONObject request) {
        try {
            open(message(request), true);
        } catch (JSONException malformed) {
            throw new IllegalArgumentException("Malformed reply request");
        }
    }

    static JSONObject message(JSONObject request) throws JSONException {
        JSONObject reply =
                new JSONObject()
                        .put("environmentId", text(request, "environmentId", false))
                        .put("threadId", text(request, "threadId", true))
                        .put("commandId", uuid(request, "commandId"))
                        .put("messageId", uuid(request, "messageId"))
                        .put("text", text(request, "text", true));
        copy(request, reply, "routeId");
        copy(request, reply, "quickTitle");
        if (request.has("modelSelection")) {
            if (!reply.getString("threadId").isEmpty()) throw new JSONException("modelSelection");
            JSONObject pick = request.getJSONObject("modelSelection");
            String provider = text(pick, "instanceId", false);
            String model = text(pick, "model", false);
            JSONObject selection = new JSONObject().put("instanceId", provider).put("model", model);
            String effort = "";
            if (pick.has("options")) {
                JSONObject options = pick.getJSONObject("options");
                if (options.length() != 1) throw new JSONException("options");
                effort = text(options, "reasoningEffort", false);
                selection.put("options", new JSONObject().put("reasoningEffort", effort));
            }
            ScenarioModels.encode(provider, model, effort);
            reply.put("modelSelection", selection);
        }
        JSONObject from = request.optJSONObject("context");
        if (from != null) {
            JSONObject context = new JSONObject();
            if (!from.optString("app").isEmpty()) copy(from, context, "app");
            copy(from, context, "picture");
            if (from.has("file")) {
                JSONObject source = from.getJSONObject("file");
                JSONObject file = new JSONObject();
                for (String key : List.of("name", "mimeType", "data")) {
                    file.put(key, text(source, key, false));
                }
                context.put("file", file);
            }
            if (context.length() > 0) reply.put("context", context);
        }
        return reply;
    }

    /** Follows a reply without sending anything. */
    void attach(JSONObject request) {
        try {
            JSONObject reply =
                    new JSONObject()
                            .put("environmentId", text(request, "environmentId", false))
                            .put("threadId", text(request, "threadId", false))
                            .put("attach", true);
            copy(request, reply, "messageId");
            copy(request, reply, "turnId");
            if (request.optBoolean("history")) reply.put("history", true);
            open(reply, false);
        } catch (JSONException malformed) {
            throw new IllegalArgumentException("Malformed reply request");
        }
    }

    /** Stops the run. The last snapshot still arrives. */
    void cancel() {
        if (call != null) call.cancel();
    }

    /**
     * Passes one tap on the card to the service, which checks it against the open request. It is
     * lost if the connection is, and the card then shows the request again.
     */
    void answer(JSONObject answer) {
        if (call == null) return;
        try {
            byte[] line =
                    (new JSONObject(answer.toString()).put("operation", "answer") + "\n")
                            .getBytes(StandardCharsets.UTF_8);
            call.write(line, "reply-answer");
        } catch (JSONException malformed) {
            throw new IllegalArgumentException("Malformed answer");
        }
    }

    /** Stops listening. The run goes on. A message or cancel already requested is still sent. */
    void close() {
        closed = true;
        if (call != null) call.detach();
        call = null;
    }

    /** Opens the conversation in Agents. Does nothing until a new thread has an id. */
    void openChat(Context from) {
        if (!thread.isEmpty()) T3Activity.openThread(from, environment, thread);
    }

    private void open(JSONObject reply, boolean send) throws JSONException {
        if (closed || call != null) throw new IllegalStateException();
        environment = reply.getString("environmentId");
        thread = reply.getString("threadId");
        call = new Call(reply, send);
        new Thread(call, "reply-stream").start();
    }

    private void deliver(Call from, JSONObject snapshot) {
        if (from != call) return;
        String id = snapshot.optString("environmentId");
        if (!id.isEmpty()) environment = id;
        id = snapshot.optString("threadId");
        if (!id.isEmpty()) thread = id;
        // Cleared first, so the listener can start the next one.
        if (FINAL.contains(snapshot.optString("state"))) call = null;
        listener.accept(snapshot);
    }

    private static String text(JSONObject from, String key, boolean empty) throws JSONException {
        Object value = from.get(key);
        if (!(value instanceof String) || (!empty && ((String) value).isEmpty()))
            throw new JSONException(key);
        return (String) value;
    }

    private static String uuid(JSONObject from, String key) throws JSONException {
        String value = text(from, key, false);
        if (!UUID.fromString(value).toString().equals(value)) throw new JSONException(key);
        return value;
    }

    private static void copy(JSONObject from, JSONObject to, String key) throws JSONException {
        if (!from.isNull(key)) to.put(key, text(from, key, false));
    }

    static byte[] line(JSONObject request) throws IOException, JSONException {
        JSONObject envelope = new JSONObject().put("operation", "reply").put("reply", request);
        byte[] line = (envelope + "\n").getBytes(StandardCharsets.UTF_8);
        if (line.length > MAX_REQUEST) throw new IOException();

        return line;
    }

    /** One connection with one request. */
    private final class Call implements Runnable {
        private final JSONObject request;
        private final boolean send;

        // Worker thread only.
        private String last;

        // Guarded by this. The socket is only set while it is safe to use.
        private LocalSocket socket;
        private boolean writing, answered, ended, cancelled, cancelSent, detached;
        private JSONObject pending;

        Call(JSONObject request, boolean send) {
            this.request = request;
            this.send = send;
        }

        synchronized void cancel() {
            cancelled = true;
            sendCancel();
            notifyAll();
        }

        synchronized void detach() {
            detached = true;
            hangUp();
            notifyAll();
        }

        synchronized JSONObject take() {
            JSONObject snapshot = pending;
            pending = null;
            return snapshot;
        }

        /** Send Stop only after the service has consumed the initial request. */
        private synchronized void sendCancel() {
            if (!cancelled || cancelSent || !answered || ended || socket == null) return;
            cancelSent = true;
            write(CANCEL, "reply-stop");
        }

        /** The service has read the request line before it says anything. */
        synchronized void write(byte[] line, String name) {
            LocalSocket connected = socket;
            if (connected == null || !answered || ended) return;
            new Thread(
                            () -> {
                                try {
                                    // One write per line, so that two never mix.
                                    connected.getOutputStream().write(line);
                                } catch (IOException lost) {
                                    // Wake the reader so the caller can reattach to confirm the
                                    // outcome.
                                    try {
                                        connected.shutdownInput();
                                    } catch (IOException ignored) {
                                    }
                                }
                            },
                            name)
                    .start();
        }

        /**
         * Whether nobody listens and nothing is left to do. The service drops a stop it hasn't
         * passed on yet when the connection closes, so a cancelled run is followed to its end.
         */
        private synchronized boolean abandoned() {
            return detached && !cancelled && (answered || !send);
        }

        /** Closing alone wouldn't wake a blocked read. */
        private synchronized void hangUp() {
            if (socket == null || !abandoned()) return;
            try {
                socket.shutdownInput();
            } catch (IOException lost) {
                // It has ended already.
            }
            try {
                socket.shutdownOutput();
            } catch (IOException lost) {
                // As above.
            }
        }

        @Override
        public void run() {
            JSONObject end;
            try (PeerRelay.Lease relay = PeerSettings.lease(app)) {
                end = follow();
            } catch (IOException | JSONException | RuntimeException failure) {
                // Not logged, because the message can quote the reply.
                end = ending("failed", "other");
            }
            // Keep the last progress snapshot ahead of the ending on the main queue.
            // It may be the only notice that a new thread was accepted before a
            // disconnect. Both surfaces need that ID to reattach without resending.
            JSONObject terminal = end;
            main.post(() -> deliver(this, terminal));
        }

        /** Returns the last snapshot. */
        private JSONObject follow() throws IOException, JSONException {
            if (!RuntimeProduct.owner(app)) throw new SecurityException();
            byte[] line = line(request);

            LocalSocket connection = connect();
            if (connection == null) return ending("interrupted", "stopped");
            try {
                // Any app can claim an abstract name, so check who is listening before sending.
                Credentials peer = connection.getPeerCredentials();
                if (peer == null || peer.getUid() != OWNER) throw new SecurityException();
                connection.setSoTimeout(FIRST_REPLY_MS);
                synchronized (this) {
                    if (unwanted()) return ending("interrupted", "stopped");
                    socket = connection;
                    writing = true;
                }
                connection.getOutputStream().write(line);
                return read(connection);
            } finally {
                synchronized (this) {
                    socket = null;
                }
                try {
                    connection.close();
                } catch (IOException ignored) {
                    // Nothing is left to release, and the result stands.
                }
            }
        }

        /** Whether it was stopped or dropped before anything was sent. */
        private synchronized boolean unwanted() {
            return send ? cancelled : abandoned();
        }

        /** Returns null if it isn't wanted any more. Nothing is sent yet, so retrying is safe. */
        private LocalSocket connect() throws IOException {
            long end = SystemClock.elapsedRealtime() + CONNECT_MS;
            while (true) {
                if (unwanted()) return null;
                LocalSocket next = new LocalSocket();
                try {
                    next.connect(SERVICE);
                    return next;
                } catch (IOException starting) {
                    next.close();
                    if (SystemClock.elapsedRealtime() >= end) throw starting;
                }
                synchronized (this) {
                    if (unwanted()) return null;
                    try {
                        wait(RETRY_MS);
                    } catch (InterruptedException stopped) {
                        throw new IOException(stopped);
                    }
                }
            }
        }

        private JSONObject read(LocalSocket connection) throws IOException, JSONException {
            InputStream in = connection.getInputStream();
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            for (int n; (n = in.read(buffer)) != -1; ) {
                int start = 0;
                for (int i = 0; i < n; i++) {
                    if (buffer[i] != '\n') continue;
                    append(line, buffer, start, i);
                    start = i + 1;
                    String json = line.toString("UTF-8");
                    line.reset();
                    JSONObject snapshot = new JSONObject(json);
                    if (snapshot.optString("environmentId").isEmpty()
                            && !snapshot.optBoolean("accepted", true)
                            && "failed".equals(snapshot.optString("state"))) {
                        snapshot.put("environmentId", request.getString("environmentId"));
                        snapshot.put("threadId", request.optString("threadId"));
                    }
                    String state = snapshot.optString("state");
                    boolean done = FINAL.contains(state);
                    if (!done && !RUNNING.contains(state)) throw new IOException();
                    last = json;
                    synchronized (this) {
                        if (!answered) connection.setSoTimeout(0);
                        answered = true;
                        ended = done;
                        sendCancel();
                        if (abandoned()) return snapshot;
                    }
                    if (done) return snapshot;
                    publish(snapshot);
                }
                append(line, buffer, start, n);
            }
            throw new EOFException();
        }

        private void append(ByteArrayOutputStream line, byte[] from, int start, int end)
                throws IOException {
            if (line.size() + end - start > MAX_SNAPSHOT) throw new IOException();
            line.write(from, start, end - start);
        }

        /** An ending the service didn't report, on top of what it last said. */
        private JSONObject ending(String state, String reason) {
            try {
                JSONObject end =
                        last != null
                                ? new JSONObject(last)
                                : new JSONObject()
                                        .put("environmentId", request.get("environmentId"))
                                        .put("threadId", request.get("threadId"))
                                        .put("turnId", request.optString("turnId"))
                                        .put("messageId", request.optString("messageId"))
                                        .put("text", "")
                                        .put("truncated", false);
                end.put("seq", end.optLong("seq") + 1).put("state", state).put("reason", reason);
                end.remove("kind");
                end.remove("accepted");
                end.remove("ask");
                end.remove("answer");
                end.remove("turns");
                synchronized (this) {
                    // Once any of it was written, only the service knows if T3 has the message.
                    if (send && !writing) end.put("accepted", false);
                }
                return end;
            } catch (JSONException impossible) {
                throw new IllegalStateException(impossible);
            }
        }

        private void publish(JSONObject snapshot) {
            synchronized (this) {
                if (detached) return;
                boolean posted = pending != null;
                try {
                    // A skipped snapshot may be the only one that says it was accepted.
                    if (posted && pending.has("accepted") && !snapshot.has("accepted"))
                        snapshot.put("accepted", pending.get("accepted"));
                    // Earlier questions are sent once.
                    if (posted && pending.has("turns") && !snapshot.has("turns"))
                        snapshot.put("turns", pending.get("turns"))
                                .put("question", pending.opt("question"));
                } catch (JSONException impossible) {
                    throw new IllegalStateException(impossible);
                }
                pending = snapshot;
                if (posted) return;
            }
            main.post(() -> deliver(this, take()));
        }
    }
}
