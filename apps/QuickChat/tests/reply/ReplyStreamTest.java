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

    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }

    /** What the card shows of a snapshot, and the answer it gives to exactly that. */
    private static void snapshot() throws Exception {
        LiveChat chat = new LiveChat();
        chat.state = new LiveReplyState("phone", "t1");
        chat.state.attached("r2");
        JSONObject s =
                new JSONObject(
                        "{\"seq\":1,\"environmentId\":\"phone\",\"threadId\":\"t1\",\"turnId\":\"r2\","
                                + "\"state\":\"waiting\",\"text\":\"\",\"answerable\":true,"
                                + "\"question\":\"Now\",\"turns\":[{\"question\":\"Before\","
                                + "\"text\":\"Then\"}],\"steps\":[{\"text\":\"Look\",\"state\":"
                                + "\"done\"}],\"ask\":{\"id\":\"a\",\"seen\":\"x\",\"kind\":"
                                + "\"command\",\"prompt\":\"ls\",\"decisions\":[\"accept\","
                                + "\"cancel\"]}}");
        check(chat.take(s, false));
        check(chat.state.question().equals("Now") && chat.state.turns.size() == 2);
        check(chat.state.steps().get(0).done() && chat.state.asks());
        LiveAsk ask = chat.state.ask;
        check(ask.canAllow && ask.canRefuse && ask.refusal.equals("cancel") && !ask.canExplain);
        JSONObject answer = chat.reply("accept", null, "");
        check(answer.length() == 3 && answer.getString("id").equals("a"));
        check(answer.getString("seen").equals("x"));
        check(answer.getString("decision").equals("accept"));
        // A change of the request never turns what the user writes about it into a message.
        chat.about = LiveAsk.Draft.change(ask);
        s.put("seq", 2).put("phoneCalls", new org.json.JSONArray().put("call"));
        s.getJSONObject("ask").put("seen", "y");
        check(chat.take(s, false) && !chat.again && chat.about != null);
        check(!chat.about.fits(chat.state.ask));
        check(chat.state.phoneCalls.equals(java.util.List.of("call")));
        chat.state.answer = "sending";
        chat.state.reconnect();
        check(chat.take(s.put("seq", 1), false) && chat.again && chat.state.answer.isEmpty());
        // Nothing of the conversation itself outlives the process.
        String saved = chat.save().toString();
        check(!saved.contains("Now") && !saved.contains("Then") && !saved.contains("Before"));
        check(LiveChat.restore(new JSONObject(saved)).state.threadId.equals("t1"));
    }

    private static final String REPLY = "Say 14:00";

    /** A chat whose user has just told the agent what to change. */
    private static LiveChat told() throws Exception {
        LiveChat chat = new LiveChat();
        chat.state = new LiveReplyState("phone", "t1");
        chat.state.attached("r1");
        check(chat.take(waiting(1, "a", "x", null, ""), false));
        chat.written = REPLY;
        check(chat.reply("decline", null, chat.written).getString("feedback").equals(REPLY));
        chat.tell(chat.written);
        chat.state.answer = "sending";
        check(chat.written.isEmpty());
        check(chat.take(waiting(2, "a", "x", "sending", ""), false) && chat.written.isEmpty());
        return chat;
    }

    private static JSONObject waiting(int seq, String id, String seen, String how, String why)
            throws Exception {
        JSONObject s = state(seq, "waiting", why).put("answerable", true);
        s.put(
                "ask",
                new JSONObject()
                        .put("id", id)
                        .put("seen", seen)
                        .put("kind", "command")
                        .put("prompt", "ls")
                        .put("feedback", true)
                        .put("decisions", new org.json.JSONArray().put("accept").put("decline")));
        if (how != null) s.put("answer", new JSONObject().put("id", "a").put("state", how));
        return s;
    }

    private static JSONObject state(int seq, String state, String why) throws Exception {
        return new JSONObject()
                .put("seq", seq)
                .put("environmentId", "phone")
                .put("threadId", "t1")
                .put("turnId", "r1")
                .put("state", state)
                .put("reason", why)
                .put("text", "");
    }

    /** What the user wrote to the agent is theirs until the agent has it. */
    private static void words() throws Exception {
        for (String how : new String[] {"failed", "stale"}) {
            LiveChat chat = told();
            check(chat.take(waiting(3, "a", "x", how, ""), false) && chat.again);
            check(chat.written.equals(REPLY));
            // Once. Clearing the field afterwards is the user's choice.
            chat.written = "";
            check(chat.take(waiting(4, "a", "x", how, ""), false) && chat.written.isEmpty());
        }
        // The request has changed, was replaced or is over, and the service says nobody got it.
        LiveChat chat = told();
        check(chat.take(waiting(3, "a", "y", "stale", ""), false) && chat.written.equals(REPLY));
        chat = told();
        check(chat.take(waiting(3, "b", "x", "stale", ""), false) && chat.written.equals(REPLY));
        chat = told();
        JSONObject over = state(3, "working", "");
        over.put("answer", new JSONObject().put("id", "a").put("state", "stale"));
        check(chat.take(over, false) && chat.written.equals(REPLY));
        // Nothing written since is lost or sent in its place.
        chat = told();
        chat.written = "Later";
        check(chat.take(waiting(3, "a", "x", "failed", ""), false));
        check(chat.written.equals(REPLY + "\n\nLater"));
        // The connection took it along.
        chat = told();
        chat.state.reconnect();
        check(chat.take(waiting(1, "a", "x", null, "offline"), false) && chat.written.isEmpty());
        check(chat.take(waiting(2, "a", "x", null, ""), false) && chat.written.equals(REPLY));
        chat = told();
        check(chat.take(state(3, "failed", "offline"), false) && chat.written.equals(REPLY));
        // T3 took it, so it is part of the conversation.
        chat = told();
        check(chat.take(state(3, "working", ""), false) && chat.written.isEmpty());
        check(chat.take(state(4, "failed", ""), false) && chat.written.isEmpty());
    }

    public static void main(String[] args) throws Exception {
        snapshot();
        words();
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
