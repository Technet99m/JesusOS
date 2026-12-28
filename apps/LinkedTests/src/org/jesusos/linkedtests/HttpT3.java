package org.jesusos.linkedtests;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.MalformedURLException;
import java.net.Proxy;
import java.net.URL;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.atomic.AtomicInteger;
import org.jesusos.assistant.fixture.linked.Destination;
import org.jesusos.assistant.fixture.linked.T3Transport;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** TEST ONLY. Sends one bounded JSON-RPC POST per call to the synthetic host, without retries. */
final class HttpT3 implements T3Transport {
    static final int MAX_REPLY = 16 * 1024;
    private static final int IO_TIMEOUT_MS = 5_000;
    private static final int CALL_TIMEOUT_MS = 10_000;

    private final URL endpoint;
    private final String sessionId;
    private final AtomicInteger ids;
    private int status = -1;

    /** Pass the same counter to a recreated client so that request IDs keep increasing. */
    HttpT3(URL endpoint, String sessionId, AtomicInteger ids) {
        this.endpoint = endpoint;
        this.sessionId = sessionId;
        this.ids = ids;
    }

    /** The only address the instrumentation can reach. */
    static URL endpoint(String port, String nonce) throws MalformedURLException {
        if (port == null
                || !port.matches("[1-9][0-9]{3,4}")
                || Integer.parseInt(port) < 1024
                || Integer.parseInt(port) > 65535
                || nonce == null
                || !nonce.matches("[0-9a-f]{32}")) {
            throw new IllegalArgumentException("Invalid fixture address");
        }
        return new URL("http://10.0.2.2:" + port + "/fixture/" + nonce);
    }

    /** The HTTP status of the latest call, or -1 if none arrived. */
    int status() {
        return status;
    }

    /** Returns the structured content, or null if there was no valid successful reply. */
    JSONObject call(String tool, JSONObject arguments) {
        status = -1;
        int id = ids.incrementAndGet();
        try {
            JSONObject request =
                    new JSONObject()
                            .put("jsonrpc", "2.0")
                            .put("id", id)
                            .put("method", "tools/call")
                            .put(
                                    "params",
                                    new JSONObject().put("name", tool).put("arguments", arguments));
            String body = post(request.toString().getBytes(StandardCharsets.UTF_8));
            return body == null ? null : content(body, id);
        } catch (IOException | JSONException unusable) {
            return null;
        }
    }

    private String post(byte[] body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) endpoint.openConnection(Proxy.NO_PROXY);
        // A read timeout alone would let a slow host send one byte at a time forever. Android's
        // disconnect also ends slow headers. The JDK's can wait, so the body loop checks too.
        long start = System.nanoTime();
        Timer timer = new Timer(true);
        timer.schedule(
                new TimerTask() {
                    @Override
                    public void run() {
                        connection.disconnect();
                    }
                },
                CALL_TIMEOUT_MS);
        try {
            connection.setConnectTimeout(IO_TIMEOUT_MS);
            connection.setReadTimeout(IO_TIMEOUT_MS);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            // A streamed body also stops the HTTP stack from replaying the request.
            connection.setFixedLengthStreamingMode(body.length);
            connection.setRequestProperty("Content-Type", "application/json");
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Accept-Encoding", "identity");
            connection.setRequestProperty("Connection", "close");
            connection.setRequestProperty("User-Agent", "LinkedTests");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            status = connection.getResponseCode();
            String type = connection.getContentType();
            if (status != HttpURLConnection.HTTP_OK
                    || type == null
                    || !type.matches("(?i)application/json(;\\s*charset=utf-8)?")
                    || connection.getContentLengthLong() > MAX_REPLY) {
                return null;
            }
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                for (int n; (n = in.read(buffer)) != -1; ) {
                    if (bytes.size() + n > MAX_REPLY
                            || System.nanoTime() - start > CALL_TIMEOUT_MS * 1_000_000L) {
                        return null;
                    }
                    bytes.write(buffer, 0, n);
                }
                // Unlike new String, a fresh decoder rejects malformed input.
                return StandardCharsets.UTF_8
                        .newDecoder()
                        .decode(ByteBuffer.wrap(bytes.toByteArray()))
                        .toString();
            }
        } finally {
            timer.cancel();
            connection.disconnect();
        }
    }

    private static JSONObject content(String body, int id) throws JSONException {
        JSONTokener tokens = new JSONTokener(body);
        Object value = tokens.nextValue();
        if (!(value instanceof JSONObject) || tokens.nextClean() != 0) {
            return null;
        }
        JSONObject reply = (JSONObject) value;
        JSONObject result = reply.optJSONObject("result");
        return "2.0".equals(reply.opt("jsonrpc"))
                        && Integer.valueOf(id).equals(reply.opt("id"))
                        && !reply.has("error")
                        && result != null
                        && Boolean.FALSE.equals(result.opt("isError"))
                ? result.optJSONObject("structuredContent")
                : null;
    }

    /** The fixture never confirms a launch, so every attempt that was sent counts as lost. */
    @Override
    public Reply launch(Launch launch) {
        if (!sessionId.equals(launch.sessionId)) {
            return Reply.of(Outcome.REVOKED);
        }
        call(
                "t3_thread_launch",
                json(
                        "environmentId", launch.destination.environmentId,
                        "projectId", launch.destination.projectId,
                        "clientRequestId", launch.requestId,
                        "title", launch.title(),
                        "message", launch.message()));
        return Reply.of(Outcome.LOST);
    }

    @Override
    public Reply find(String session, String requestId, Destination to) {
        if (!sessionId.equals(session)) {
            return Reply.of(Outcome.REVOKED);
        }
        JSONObject content =
                call(
                        "t3_thread_list",
                        json(
                                "environmentId", to.environmentId,
                                "projectId", to.projectId,
                                "clientRequestId", requestId));
        JSONArray threads = content == null ? null : content.optJSONArray("threads");
        // An incomplete or ambiguous list says nothing about whether the launch happened.
        if (threads == null || threads.length() > 1 || !content.isNull("nextCursor")) {
            return Reply.of(Outcome.LOST);
        }
        if (threads.length() == 0) {
            return Reply.of(Outcome.MISSING);
        }
        JSONObject thread = threads.optJSONObject(0);
        return thread == null
                ? Reply.of(Outcome.LOST)
                : accepted(thread, to.environmentId, string(thread, "projectId"));
    }

    @Override
    public Reply send(
            String session, String requestId, Destination to, String threadId, String instruction) {
        if (!sessionId.equals(session)) {
            return Reply.of(Outcome.REVOKED);
        }
        JSONObject content =
                call(
                        "t3_thread_send",
                        json(
                                "environmentId", to.environmentId,
                                "threadId", threadId,
                                "clientRequestId", requestId,
                                "message", instruction));
        // This reply has no project. LinkedThreads requires the thread it already bound to one.
        return content != null
                        && "started".equals(content.opt("delivery"))
                        && "running".equals(content.opt("status"))
                ? accepted(content, to.environmentId, to.projectId)
                : Reply.of(Outcome.LOST);
    }

    /** Requires the reported link to name the requested host and the reported thread. */
    private static Reply accepted(JSONObject thread, String environmentId, String projectId) {
        String id = string(thread, "threadId");
        String link = string(thread, "link");
        return !id.isEmpty()
                        && !projectId.isEmpty()
                        && link.equals("t3-thread://v2/" + environmentId + "/" + id)
                ? Reply.accepted(new Destination(environmentId, projectId), id, link)
                : Reply.of(Outcome.LOST);
    }

    private static String string(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    static JSONObject json(String... pairs) {
        try {
            JSONObject object = new JSONObject();
            for (int i = 0; i < pairs.length; i += 2) {
                object.put(pairs[i], pairs[i + 1]);
            }
            return object;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
