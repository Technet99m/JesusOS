package org.jesusos.assistant;

import android.graphics.Bitmap;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jesusos.assistant.LiveReplySource.Edit;
import org.jesusos.assistant.LiveReplySource.Subject;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One conversation of the quick chat, or a prompt that isn't one yet. Main thread only. */
final class LiveChat {
    private static final int MAX_NAME = 80;

    /** Null until the first question is sent. */
    LiveReplyState state;

    ReplyStream stream;
    JSONObject request;

    /** What the last question was about. Its picture is in the request. */
    Subject<Bitmap> sentAbout;

    /** What the next question is about. */
    Subject<Bitmap> subject;

    /** Where the last question with a subject was asked. Drafts only go there. */
    LiveReplySource source = LiveReplySource.NONE;

    /** The field that already holds an answer from this chat, or null. */
    String inserted;

    // Unlike the last inserted field, this action belongs only to the current answer.
    Edit edit = Edit.CLOSED;

    /** The linked machine from the settings, or null. Only a new conversation can choose it. */
    JSONObject peer;

    boolean remote;

    /** Unsent text, and what was there before the user started to speak. */
    String written = "", spokenAfter = "";

    /** The user's own words that went along with an answer, until they are known to be taken. */
    private static final class Told {
        final LiveAsk to;
        final String text;

        /** Written as one of the answers to pick. The request still shows it while it is open. */
        final boolean picked;

        /** Whether the agent has it. A request that is open after that has lost it again. */
        boolean taken;

        Told(LiveAsk to, String text, boolean picked) {
            this.to = to;
            this.text = text;
            this.picked = picked;
        }
    }

    // By attempt. An outcome can come after its request has closed and another one was answered.
    private final Map<String, Told> told = new LinkedHashMap<>();

    /** The newest answer from here, and the request it was for. */
    private String attempt = "", answered = "";

    /** Whether the last snapshot gave words back whose request is no longer open. */
    boolean returned;

    int note;

    /** Whether the user had seen the end of a restored run. */
    boolean read;

    /** Failed attempts to follow the current run again since its last snapshot. */
    int lost;

    final LiveAsk.Guard guard = new LiveAsk.Guard();
    LiveAsk.Picks picks = new LiveAsk.Picks();

    /** Whether the last snapshot allows one more answer, which the guard has to hear. */
    boolean again;

    /** What the message field is for instead of a question, or null. */
    LiveAsk.Draft about;

    boolean live() {
        return state != null && state.live();
    }

    /** Whether the question goes to a linked machine. */
    boolean away() {
        return state == null ? remote : !state.local;
    }

    /** Whether a question has to wait for the end of the current answer. */
    boolean held() {
        return state != null && !state.canReply();
    }

    boolean unsent() {
        return !written.trim().isEmpty();
    }

    /** What the line and the list call it. */
    String name(boolean shorter) {
        if (state == null) return "";
        // T3 names a thread only after its first answer.
        boolean named = !state.title.isEmpty() && !state.title.equals("New thread");
        String asked = state.question().replaceAll("\\s+", " ").strip();
        return named && (shorter || asked.isEmpty()) ? state.title : asked;
    }

    void close() {
        if (stream != null) stream.close();
        stream = null;
    }

    void dropPicture() {
        if (subject == null || subject.picture == null) return;
        subject.picture.recycle();
        subject.picture = null;
    }

    /** Keep the conversation and its observation IDs separate from permissions to reuse input. */
    void clearContext() {
        if (state != null) state.discardRequest();
        request = null;
        sentAbout = null;
        source = LiveReplySource.NONE;
        inserted = null;
        edit = Edit.CLOSED;
        note = 0;
    }

    void retireField() {
        edit = Edit.CLOSED;
        source = source.withoutReplacement(source.field);
        inserted = null;
    }

    /** Takes one snapshot. Returns false if it isn't about what this chat shows. */
    boolean take(JSONObject s, boolean refused) {
        if (!state.apply(
                s.optLong("seq"),
                string(s, "environmentId"),
                string(s, "threadId"),
                string(s, "turnId"),
                string(s, "state"),
                string(s, "text"),
                s.optBoolean("truncated"),
                string(s, "reason"),
                string(s, "kind"),
                refused,
                s.optString("promptId", ""))) return false;
        String title = name(s, "title"), machine = name(s, "environment");
        if (!title.isEmpty()) state.title = title;
        if (!machine.isEmpty()) state.machine = machine;
        state.capped = s.optBoolean("capped");
        JSONArray turns = s.optJSONArray("turns");
        if (turns != null) {
            List<LiveReplyState.Turn> earlier = new ArrayList<>();
            for (int i = 0; i < turns.length(); i++) {
                JSONObject turn = turns.optJSONObject(i);
                if (turn == null) continue;
                LiveReplyState.Turn old = new LiveReplyState.Turn(asked(string(turn, "question")));
                old.answer = string(turn, "text");
                old.cut = turn.optBoolean("truncated");
                old.steps = steps(turn.optJSONArray("steps"));
                earlier.add(old);
            }
            state.recall(earlier, asked(string(s, "question")));
        }
        JSONArray answers = s.optJSONArray("answers");
        LiveAsk before = state.ask;
        JSONArray calls = s.optJSONArray("phoneCalls");
        if (calls != null) {
            List<String> names = new ArrayList<>();
            for (int i = 0; i < calls.length(); i++) names.add(calls.optString(i));
            state.phoneCalls = names;
        }
        Map<String, String> outcomes = new LinkedHashMap<>();
        for (int i = 0; answers != null && i < answers.length(); i++) {
            JSONObject each = answers.optJSONObject(i);
            if (each != null) outcomes.put(string(each, "attempt"), string(each, "state"));
        }
        // Only the newest answer counts here. An older one to the same request may be listed too.
        String how = outcomes.get(attempt);
        // The request stays blocked until T3 closes it.
        if ("taken".equals(how)) how = "sending";
        if (state.detail(
                s.has("steps") ? steps(s.optJSONArray("steps")) : null,
                ask(s.optJSONObject("ask")),
                s.optBoolean("answerable"),
                how == null ? "" : answered,
                how == null ? "" : how)) again = true;
        settle(outcomes);
        // What the user writes about the old request stays. Sending it then says what happened.
        if (state.ask == null || !state.ask.same(before)) picks = new LiveAsk.Picks();
        return true;
    }

    /** Puts a text back into the field, before anything written since. */
    void giveBack(String text) {
        written = unsent() ? text + "\n\n" + written : text;
    }

    /**
     * A closed request isn't proof that the agent got the answer. Somebody else may have answered it
     * first, and then the service says so only later. So the words stay here until their own
     * outcome. Without one they come back at the end of the run.
     */
    private void settle(Map<String, String> outcomes) {
        returned = false;
        for (Iterator<Map.Entry<String, Told>> all = told.entrySet().iterator(); all.hasNext(); ) {
            Map.Entry<String, Told> next = all.next();
            Told each = next.getValue();
            String how = outcomes.getOrDefault(next.getKey(), "");
            boolean open = state.ask != null && state.ask.id.equals(each.to.id);
            if (how.equals("taken")) each.taken = true;
            boolean refused =
                    how.equals("failed")
                            || how.equals("stale")
                            || open && again && next.getKey().equals(attempt);
            if (!refused && !state.ended() && (open || state.reconnecting || !each.taken)) continue;
            all.remove();
            if (!refused && each.taken) continue;
            if (each.picked && each.to.same(state.ask)) continue;
            giveBack(each.text);
            returned |= !open;
        }
    }

    /** A rewrite was sent with instructions around it. Only the user's own words are shown. */
    private static String asked(String question) {
        return LiveReplySource.instruction(question);
    }

    private static List<LiveReplyState.Step> steps(JSONArray from) {
        List<LiveReplyState.Step> out = new ArrayList<>();
        for (int i = 0; from != null && i < from.length(); i++) {
            JSONObject step = from.optJSONObject(i);
            if (step != null)
                out.add(new LiveReplyState.Step(string(step, "text"), string(step, "state")));
        }
        return out;
    }

    private static LiveAsk ask(JSONObject s) {
        if (s == null) return null;
        List<LiveAsk.Question> questions = new ArrayList<>();
        JSONArray list = s.optJSONArray("questions");
        for (int i = 0; list != null && i < list.length(); i++) {
            JSONObject q = list.optJSONObject(i);
            if (q == null) return null;
            List<LiveAsk.Choice> choices = new ArrayList<>();
            JSONArray options = q.optJSONArray("options");
            for (int j = 0; options != null && j < options.length(); j++) {
                JSONObject o = options.optJSONObject(j);
                if (o == null) return null;
                choices.add(
                        new LiveAsk.Choice(
                                string(o, "label"), string(o, "note"), string(o, "value")));
            }
            questions.add(
                    new LiveAsk.Question(
                            string(q, "id"),
                            string(q, "question"),
                            choices,
                            q.optBoolean("many"),
                            q.optBoolean("custom")));
        }
        List<String> notes = new ArrayList<>();
        for (String key : List.of("app", "reason", "warning"))
            if (!string(s, key).isEmpty()) notes.add(string(s, key));
        String decisions = String.valueOf(s.optJSONArray("decisions"));
        return new LiveAsk(
                string(s, "id"),
                string(s, "seen"),
                string(s, "kind"),
                "",
                string(s, "prompt"),
                notes,
                questions,
                decisions.contains("\"accept\""),
                decisions.contains("\"decline\"") || decisions.contains("\"cancel\""),
                s.optBoolean("feedback"),
                s.optBoolean("truncated"),
                false,
                decisions.contains("\"decline\"") ? "decline" : "cancel");
    }

    /**
     * The line that answers the request as it was shown. Exactly one of the two is given. The user's
     * own words go along, and come back if the agent doesn't get them.
     */
    JSONObject reply(String decision, Map<String, List<String>> answers, String feedback) {
        attempt = UUID.randomUUID().toString();
        answered = state.ask.id;
        try {
            JSONObject out =
                    new JSONObject()
                            .put("attempt", attempt)
                            .put("id", state.ask.id)
                            .put("seen", state.ask.seen);
            if (!decision.isEmpty()) out.put("decision", decision);
            if (!feedback.isEmpty()) {
                out.put("feedback", feedback);
                told.put(attempt, new Told(state.ask, feedback, false));
                written = "";
            }
            if (answers != null) {
                JSONObject all = new JSONObject();
                for (Map.Entry<String, List<String>> e : answers.entrySet())
                    all.put(e.getKey(), new JSONArray(e.getValue()));
                out.put("answers", all);
                // Those the user wrote instead of picking one.
                List<String> own = new ArrayList<>();
                for (LiveAsk.Question q : state.ask.questions)
                    if (!picks.other(q).isEmpty()) own.add(picks.other(q));
                if (!own.isEmpty())
                    told.put(attempt, new Told(state.ask, String.join("\n\n", own), true));
            }
            return out;
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    // What outlives the process. Never a question, an answer or a picture.

    JSONObject save() throws JSONException {
        return new JSONObject()
                .put("at", System.currentTimeMillis())
                .put("environment", state.environmentId)
                .put("local", state.local)
                .put("machine", state.machine)
                .put("route", state.route)
                .put("selection", state.selection)
                .put("stopRequested", state.stopRequested())
                .put("over", state.settled() && state.seen)
                .put("thread", state.threadId)
                .put("turn", state.turnId)
                .put("queued", state.queued)
                .put("message", state.messageId);
    }

    static LiveChat restore(JSONObject saved) {
        LiveChat chat = new LiveChat();
        chat.read = saved.optBoolean("over");
        LiveReplyState state =
                new LiveReplyState(saved.optString("environment"), saved.optString("thread"));
        state.local = saved.optBoolean("local", true);
        state.machine = saved.optString("machine");
        state.route = saved.optString("route");
        state.selection = saved.optString("selection");
        state.attached(saved.optString("turn"));
        state.queued = saved.optBoolean("queued");
        if (saved.optBoolean("stopRequested")) state.restoreStop();
        state.messageId = saved.optString("message");
        state.reconnect();
        chat.state = state;
        return chat;
    }

    static String string(JSONObject from, String key) {
        return from.isNull(key) ? "" : from.optString(key);
    }

    /** A name from another machine, without anything that could disguise it. */
    private static String name(JSONObject from, String key) {
        String name = string(from, key).replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        return name.length() <= MAX_NAME ? name : name.substring(0, MAX_NAME) + "…";
    }
}
