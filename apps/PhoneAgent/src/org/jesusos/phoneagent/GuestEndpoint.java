package org.jesusos.phoneagent;

import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Local to this Android kernel. No TCP listener, network permission or shell intermediary. */
final class GuestEndpoint implements AutoCloseable {
    private static final String NAME = "org.jesusos.phoneagent.v1";
    // Decisions lets one act at a time wait for the next screen. The rest answer promptly, so a
    // cancellation always finds a free worker. Further clients wait in the socket's backlog.
    private static final int WORKERS = 4;
    private final Context context;
    private final LocalServerSocket listener;
    private final Thread[] workers = new Thread[WORKERS];
    private volatile boolean closed;

    GuestEndpoint(Context context) {
        this.context = context.getApplicationContext();
        LocalServerSocket server = null;
        try {
            server = new LocalServerSocket(NAME);
        } catch (IOException unavailable) {
            // Refuse service if another process already owns the socket.
        }
        listener = server;
        if (server == null) return;
        for (int i = 0; i < WORKERS; i++) {
            workers[i] = new Thread(this::serve, "phone-guest-" + i);
            workers[i].start();
        }
    }

    private void serve() {
        try {
            while (!closed) {
                LocalSocket client;
                try {
                    client = listener.accept();
                } catch (IOException failed) {
                    // Closed, or briefly out of descriptors.
                    if (!closed) Thread.sleep(100);
                    continue;
                }
                try (LocalSocket peer = client) {
                    if (closed || !Access.caller(context, peer)) continue;
                    peer.setSoTimeout(3000);
                    JSONObject request = read(peer.getInputStream());
                    byte[] response = respond(request);
                    OutputStream out = peer.getOutputStream();
                    out.write(response);
                    out.write('\n');
                    out.flush();
                } catch (IOException | JSONException | RuntimeException ignored) {
                    // Never print any part of a request or retry an uncertain input.
                }
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private byte[] respond(JSONObject request) throws JSONException, InterruptedException {
        // These check access themselves, so a request can still be cancelled once access is off.
        // An action still queued behind a cancellation must not run before it is settled.
        Decisions.Decision held =
                "cancel".equals(request.opt("op")) ? Decisions.hold(request.opt("taskId")) : null;
        byte[] consent;
        try {
            consent = InteractiveConsent.handle(context, request);
        } finally {
            if (held != null) Decisions.release(held);
        }
        if (consent != null) return consent;
        if (!Access.enabled(context)) return Decisions.state("disabled");
        byte[] result = Decisions.exchange(request);
        return Access.enabled(context) ? result : Decisions.state("disabled");
    }

    private static JSONObject read(InputStream input) throws IOException, JSONException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        while (bytes.size() <= 4096) {
            int next = input.read();
            if (next < 0) break;
            if (next == '\n') {
                JSONTokener json =
                        new JSONTokener(
                                StandardCharsets.UTF_8
                                        .newDecoder()
                                        .decode(ByteBuffer.wrap(bytes.toByteArray()))
                                        .toString());
                Object value = json.nextValue();
                if (value instanceof JSONObject && json.nextClean() == 0) return (JSONObject) value;
                break;
            }
            bytes.write(next);
        }
        throw new IOException();
    }

    @Override
    public void close() {
        InteractiveConsent.close();
        closed = true;
        if (listener == null) return;
        for (Thread worker : workers) worker.interrupt();
        try {
            // Closing alone does not wake a blocked accept, which would keep the name in use.
            Os.shutdown(listener.getFileDescriptor(), OsConstants.SHUT_RDWR);
        } catch (ErrnoException ignored) {
        }
        try {
            listener.close();
        } catch (IOException ignored) {
        }
    }
}
