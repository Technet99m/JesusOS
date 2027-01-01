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
        check(chat.state.phoneCalls.equals(java.util.List.of("call")) && !chat.state.capped);
        check(chat.take(new JSONObject(s.toString()).put("seq", 3).put("capped", true), false));
        check(chat.state.capped);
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

    private static JSONObject verdict(JSONObject s, String id, String how) throws Exception {
        return s.put("answer", new JSONObject().put("id", id).put("state", how));
    }

    /** The request can close before the service says that the answer came too late. */
    private static void lateVerdicts() throws Exception {
        for (String how : new String[] {"stale", "failed"}) {
            LiveChat chat = told();
            // Somebody else answered it. Nobody has said yet what became of this answer.
            check(chat.take(state(3, "working", ""), false) && chat.written.isEmpty());
            check(chat.take(state(4, "working", ""), false) && chat.written.isEmpty());
            check(!chat.returned);
            check(chat.take(verdict(state(5, "working", ""), "a", how), false));
            check(chat.written.equals(REPLY) && chat.returned);
            // Once.
            chat.written = "";
            check(chat.take(verdict(state(6, "working", ""), "a", how), false));
            check(chat.written.isEmpty() && !chat.returned);
        }
        // Another request is open by then. Its own verdict never returns these words.
        LiveChat chat = told();
        check(chat.take(waiting(3, "b", "z", null, ""), false) && chat.written.isEmpty());
        check(chat.take(verdict(waiting(4, "b", "z", null, ""), "b", "stale"), false));
        check(chat.written.isEmpty());
        check(chat.take(verdict(waiting(5, "b", "z", null, ""), "a", "stale"), false));
        check(chat.written.equals(REPLY) && chat.state.ask.id.equals("b"));
        // Two answers wait for their verdicts, which come in any order.
        chat = told();
        check(chat.take(waiting(3, "b", "z", null, ""), false));
        chat.tell("Second");
        check(chat.take(verdict(waiting(4, "b", "z", null, ""), "a", "stale"), false));
        check(chat.written.equals(REPLY));
        chat.written = "";
        check(chat.take(verdict(waiting(5, "b", "z", null, ""), "b", "failed"), false));
        check(chat.written.equals("Second") && !chat.returned);
        // The run ends and the service never had the answer.
        chat = new LiveChat();
        chat.state = new LiveReplyState("phone", "t1");
        chat.state.attached("r1");
        check(chat.take(waiting(1, "a", "x", null, ""), false));
        chat.tell(REPLY);
        check(chat.take(state(2, "complete", ""), false) && chat.written.equals(REPLY));
    }

    private static JSONObject question(int seq, String seen, String how) throws Exception {
        JSONObject s = waiting(seq, "a", seen, how, "");
        JSONObject choice = new JSONObject().put("label", "Amber").put("value", "Amber");
        s.getJSONObject("ask")
                .put("kind", "question")
                .put(
                        "questions",
                        new org.json.JSONArray()
                                .put(
                                        new JSONObject()
                                                .put("id", "color")
                                                .put("question", "Which?")
                                                .put("custom", true)
                                                .put(
                                                        "options",
                                                        new org.json.JSONArray().put(choice))));
        return s;
    }

    /** An answer of one's own is the user's text too. A picked one is not. */
    private static void ownAnswers() throws Exception {
        for (boolean own : new boolean[] {true, false}) {
            LiveChat chat = new LiveChat();
            chat.state = new LiveReplyState("phone", "t1");
            chat.state.attached("r1");
            check(chat.take(question(1, "x", null), false));
            LiveAsk.Question color = chat.state.ask.questions.get(0);
            if (own) chat.picks.write(color, "Teal");
            else chat.picks.toggle(color, "Amber");
            chat.tellPicks();
            chat.state.answer = "sending";
            check(chat.take(question(2, "x", "sending"), false) && chat.written.isEmpty());
            // While the same question is open, the answer stays where it was written.
            check(chat.take(question(3, "x", "failed"), false) && chat.again);
            check(chat.written.isEmpty() && chat.picks.complete(chat.state.ask) != null);
            chat.again = false; // As the card does after each snapshot.
            chat.tellPicks();
            check(chat.take(question(4, "x", "sending"), false));
            check(chat.take(state(5, "working", ""), false) && chat.written.isEmpty());
            check(chat.take(verdict(state(6, "working", ""), "a", "stale"), false));
            check(chat.written.equals(own ? "Teal" : "") && chat.returned == own);
        }
        // The question changed under the answer.
        LiveChat chat = new LiveChat();
        chat.state = new LiveReplyState("phone", "t1");
        chat.state.attached("r1");
        check(chat.take(question(1, "x", null), false));
        chat.picks.write(chat.state.ask.questions.get(0), "Teal");
        chat.tellPicks();
        check(chat.take(question(2, "y", "stale"), false) && chat.written.equals("Teal"));
        check(chat.picks.complete(chat.state.ask) == null);
    }

    public static void main(String[] args) throws Exception {
        snapshot();
        words();
        lateVerdicts();
        ownAnswers();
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
