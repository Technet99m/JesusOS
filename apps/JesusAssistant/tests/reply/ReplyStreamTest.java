package org.jesusos.assistant;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/** Exercise both the allowlist and the newline-delimited envelope sent to the phone service. */
public final class ReplyStreamTest {
    private static JSONObject sent(JSONObject request) throws Exception {
        byte[] line = ReplyStream.line(ReplyStream.message(request));
        String json = new String(line, StandardCharsets.UTF_8);
        if (json.indexOf('\n') != json.length() - 1) throw new AssertionError();
        JSONObject envelope = new JSONObject(json);
        if (!envelope.getString("operation").equals("reply")) throw new AssertionError();
        return envelope.getJSONObject("reply");
    }

    private static void rejected(JSONObject request) throws Exception {
        try {
            sent(request);
            throw new AssertionError("Invalid selection sent");
        } catch (JSONException | IllegalArgumentException expected) {
            // Rejected before opening the socket.
        }
    }

    public static void main(String[] args) throws Exception {
        for (String environment : new String[] {"local", "peer"}) {
            JSONObject request =
                    new JSONObject()
                            .put("environmentId", environment)
                            .put("threadId", "")
                            .put("commandId", UUID.randomUUID().toString())
                            .put("messageId", UUID.randomUUID().toString())
                            .put("text", "Ask");
            if (environment.equals("peer")) request.put("routeId", "linked-route");
            if (sent(request).has("modelSelection")) throw new AssertionError();
            JSONObject pick = new JSONObject().put("instanceId", "p").put("model", "common");
            request.put("modelSelection", pick);
            JSONObject model = sent(request).getJSONObject("modelSelection");
            if (!model.getString("instanceId").equals("p")
                    || !model.getString("model").equals("common")
                    || model.has("options")) throw new AssertionError();
            JSONObject options = new JSONObject().put("reasoningEffort", "high");
            pick.put("options", options);
            JSONObject reply = sent(request);
            if (!reply.getJSONObject("modelSelection")
                    .getJSONObject("options")
                    .getString("reasoningEffort")
                    .equals("high")) throw new AssertionError();
            if (environment.equals("peer") && !reply.getString("routeId").equals("linked-route"))
                throw new AssertionError();
            options.put("other", true);
            rejected(request);
            options.remove("other");
            for (Object bad : new Object[] {"", "invalid effort", true, JSONObject.NULL}) {
                options.put("reasoningEffort", bad);
                rejected(request);
            }
            options.put("reasoningEffort", "low");
            request.put("threadId", "existing");
            rejected(request);
            request.remove("modelSelection");
            if (sent(request).has("modelSelection")) throw new AssertionError();
        }
    }
}
