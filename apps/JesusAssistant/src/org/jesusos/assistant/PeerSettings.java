package org.jesusos.assistant;

import android.content.Context;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.net.Uri;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** The UI caches only routing hints. The runtime verifies the machine and project on every call. */
final class PeerSettings {
    private static final String NAME = "jesusos_trust";

    private PeerSettings() {}

    static JSONObject selected(Context app) {
        if (!RuntimeProduct.owner(app) || !ScreenCapture.unlocked(app)) return null;
        try {
            String saved =
                    app.getSharedPreferences("reply-route", Context.MODE_PRIVATE)
                            .getString("route", "");
            return saved.isEmpty() ? null : new JSONObject(saved);
        } catch (Exception invalid) {
            return null;
        }
    }

    static PeerRelay.Lease lease(Context app) {
        return lease(
                app,
                app.getSharedPreferences("reply-route", Context.MODE_PRIVATE)
                        .getString("origin", ""));
    }

    private static PeerRelay.Lease lease(Context app, String origin) {
        if (origin == null || origin.isEmpty() || !RuntimeProduct.owner(app)) return null;
        try {
            return PeerRelay.acquire(app.getApplicationContext(), origin);
        } catch (IllegalArgumentException invalid) {
            // A stale setting must never prevent a local reply or disconnect.
            return null;
        }
    }

    private static void save(Context app, JSONObject status) throws Exception {
        JSONObject route = new JSONObject();
        for (String key :
                new String[] {
                    "environmentId", "label", "routeId", "projectId", "project", "attachments"
                }) {
            Object value = status.opt(key);
            if ("attachments".equals(key)) {
                if (!(value instanceof Boolean)) throw new IOException();
            } else {
                if (!(value instanceof String) || ((String) value).length() > 512)
                    throw new IOException();
                if (key.endsWith("Id") && !((String) value).matches("[a-zA-Z0-9_:-]{0,256}"))
                    throw new IOException();
                value = ((String) value).replaceAll("[\\p{Cc}\\p{Cf}]", " ");
            }
            route.put(key, value);
        }
        boolean active =
                !route.optString("environmentId").isEmpty()
                        && !route.optString("projectId").isEmpty()
                        && !route.optString("routeId").isEmpty();
        app.getSharedPreferences("reply-route", Context.MODE_PRIVATE)
                .edit()
                .putString("origin", status.getString("origin"))
                .putString("route", active ? route.toString() : "")
                .apply();
    }

    // A private build may include one CA for exactly one HTTPS host. Carry its
    // public bytes to the runtime only if this link names that host.
    private static void trust(Context app, JSONObject request) throws Exception {
        Resources resources = app.getResources();
        int xml = resources.getIdentifier(NAME, "xml", app.getPackageName());
        if (xml == 0) return;
        String host = Uri.parse(request.getString("url")).getHost();
        try (XmlResourceParser parser = resources.getXml(xml)) {
            while (parser.next() != XmlResourceParser.END_DOCUMENT) {
                if (parser.getEventType() != XmlResourceParser.START_TAG
                        || !"domain".equals(parser.getName())) continue;
                if (!parser.nextText().equalsIgnoreCase(host)) return;
                int raw = resources.getIdentifier(NAME, "raw", app.getPackageName());
                try (InputStream in = resources.openRawResource(raw)) {
                    request.put("ca", new String(in.readAllBytes(), StandardCharsets.US_ASCII));
                }
                return;
            }
        }
    }

    static JSONObject call(Context app, JSONObject input) throws Exception {
        if (!RuntimeProduct.owner(app) || !ScreenCapture.unlocked(app))
            throw new SecurityException();
        JSONObject request = new JSONObject(input.toString());
        if ("link".equals(request.getString("action"))) trust(app, request);
        byte[] line =
                (new JSONObject().put("operation", "peer").put("peer", request).toString() + "\n")
                        .getBytes(StandardCharsets.UTF_8);
        if (line.length > 32 * 1024) throw new IOException();
        String action = request.getString("action");
        try (PeerRelay.Lease relay =
                        "status".equals(action)
                                ? null
                                : "link".equals(action)
                                        ? lease(app, request.getString("url"))
                                        : lease(app);
                LocalSocket socket = new LocalSocket()) {
            socket.connect(
                    new LocalSocketAddress(
                            "org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT));
            if (socket.getPeerCredentials().getUid() != 5901 || !ScreenCapture.unlocked(app))
                throw new SecurityException();
            socket.setSoTimeout(105000);
            socket.getOutputStream().write(line);
            JSONObject status = T3Runtime.read(socket.getInputStream());
            if (status.has("error")) throw new IOException();
            save(app, status);
            return status;
        }
    }
}
