package org.jesusos.assistant;

import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.SystemClock;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeoutException;
import org.json.JSONObject;

/** Only the signed system package can request a browser session from the local runtime. */
final class T3Runtime {
    private static final int OWNER = 5901;
    private static final LocalSocketAddress SERVICE =
            new LocalSocketAddress("org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT);

    private T3Runtime() {}

    static synchronized JSONObject call(Context app, String op, String thread, String title)
            throws Exception {
        return call(
                app,
                op,
                new JSONObject().put("operation", op).put("threadId", thread).put("title", title));
    }

    /** One picture that an answer shows, in Base64. It must not hold up the other calls. */
    static String picture(Context app, String thread, String path) throws Exception {
        return call(
                        app,
                        "quickPicture",
                        new JSONObject()
                                .put("operation", "quickPicture")
                                .put("threadId", thread)
                                .put("path", path))
                .getString("picture");
    }

    private static JSONObject call(Context app, String op, JSONObject request) throws Exception {
        if (!RuntimeProduct.owner(app)) throw new SecurityException();
        byte[] line = (request.toString() + "\n").getBytes(StandardCharsets.UTF_8);
        if (line.length > 16384) throw new IllegalArgumentException();
        long end = SystemClock.elapsedRealtime() + 105000;
        do {
            try (LocalSocket socket = new LocalSocket()) {
                try {
                    socket.connect(SERVICE);
                } catch (IOException starting) {
                    if (!op.equals("list") && !op.equals("web")) throw starting;
                    Thread.sleep(400);
                    continue;
                }
                if (socket.getPeerCredentials().getUid() != OWNER) throw new SecurityException();
                // A queued create may still commit. Wait through the bridge deadline and never
                // replay it.
                socket.setSoTimeout(
                        op.equals("new")
                                ? 210000
                                : op.equals("web")
                                        ? 95000
                                        : op.equals("preflight") ? 40000 : 30000);
                socket.getOutputStream().write(line);
                JSONObject reply = read(socket.getInputStream());
                if (reply.has("error")) throw new IOException();
                return reply;
            }
        } while (SystemClock.elapsedRealtime() < end);
        throw new TimeoutException();
    }

    static JSONObject read(InputStream stream) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = stream.read(buffer)) != -1; ) {
            if (out.size() + n > 4194304) throw new IOException();
            for (int i = 0; i < n; i++) {
                if (buffer[i] == '\n') {
                    if (i != n - 1) throw new IOException();
                    out.write(buffer, 0, i);
                    return new JSONObject(out.toString("UTF-8"));
                }
            }
            out.write(buffer, 0, n);
        }
        throw new IOException();
    }
}
