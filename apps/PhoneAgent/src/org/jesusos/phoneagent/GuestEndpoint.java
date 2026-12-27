package org.jesusos.phoneagent;

import android.content.Context;
import android.net.LocalServerSocket;
import android.net.LocalSocket;

import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** Local to this Android kernel. No TCP listener, network permission or shell intermediary. */
final class GuestEndpoint implements AutoCloseable {
    private static final String NAME = "org.jesusos.phoneagent.v1";
    private static final int AGENT_UID = 29001;
    private final Context context;
    private LocalServerSocket listener;
    private final Thread worker = new Thread(this::serve, "phone-guest");

    GuestEndpoint(Context context) {
        this.context = context.getApplicationContext();
        worker.start();
    }

    private void serve() {
        try (LocalServerSocket server = new LocalServerSocket(NAME)) {
            synchronized (this) {
                if (worker.isInterrupted()) return;
                listener = server;
            }
            while (!worker.isInterrupted()) {
                LocalSocket client = server.accept();
                try (LocalSocket peer = client) {
                    if (peer.getPeerCredentials().getUid() != AGENT_UID) continue;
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
        } catch (IOException unavailable) {
            // Refuse service if another process already owns the socket.
        }
    }

    private byte[] respond(JSONObject request) throws JSONException, InterruptedException {
        String op = request.optString("op");
        if (!Access.enabled(context)) return Decisions.state("disabled");
        if (request.length() == 1 && "status".equals(op))
            return Decisions.state(Decisions.status());
        if (request.length() == 1 && "observe".equals(op)) {
            byte[] current = Decisions.observe();
            return current == null ? Decisions.state(Decisions.status()) : current;
        }
        if ("act".equals(op) && request.length() == 3 && request.opt("id") instanceof String) {
            byte[] next =
                    Decisions.next(request.getString("id"), request.getJSONObject("decision"));
            return Access.enabled(context) ? next : Decisions.state("disabled");
        }
        return Decisions.state("invalid");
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
    public synchronized void close() {
        worker.interrupt();
        if (listener != null) {
            try {
                listener.close();
            } catch (IOException ignored) {
            }
        }
    }
}
