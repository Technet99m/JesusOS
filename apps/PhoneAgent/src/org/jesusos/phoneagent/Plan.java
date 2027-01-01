package org.jesusos.phoneagent;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** One checked action with its target, ready to run once. */
final class Plan {
    interface Commit {
        /**
         * Runs the action and returns what the model may know. A {@link Refusal} means that nothing
         * was changed. After any other exception the outcome counts as unknown. {@code gone} is
         * true once nobody waits for the result. An action that waited for the user holds up other
         * approved ones, so it has to return within ten seconds.
         */
        JSONObject run(BooleanSupplier gone) throws Refusal, JSONException;
    }

    final String kind, title, text, app;
    final Commit commit;
    final List<String> facts = new ArrayList<>();
    private boolean shows;

    private Plan(String kind, String title, String text, String app, Commit commit) {
        this.kind = kind;
        this.title = title;
        this.text = text;
        this.app = app;
        this.commit = commit;
    }

    /** For an operation in {@link ActionPolicy}. It can still use {@link #ask} for some targets. */
    static Plan free(Commit commit) {
        return new Plan(null, "", "", "", commit);
    }

    /** Like {@link #free}, for a screen that opens. It needs an owner who can see it. */
    static Plan show(Commit commit) {
        Plan plan = free(commit);
        plan.shows = true;
        return plan;
    }

    /**
     * The user has to agree first. They see all of this text, so it must name the exact effect.
     * Write it here or quote it. Text from the model or an app is never the title.
     *
     * @param kind a kind of question in {@link AskFirst}
     * @param title the question, with its verb and target, on one line
     * @param text the complete effect, such as the message that is sent
     * @param app the label and package of the target app, or empty
     */
    static Plan ask(String kind, String title, String text, String app, Commit commit) {
        if (!ActionPolicy.KINDS.contains(kind)) throw new IllegalArgumentException("kind");
        return new Plan(kind, title, text, app, commit);
    }

    /**
     * Whatever else identifies the target, such as a version, a signer or a hash of its content. If
     * one differs after the user's approval, nothing runs.
     */
    Plan bind(Object... values) {
        for (Object value : values) facts.add(String.valueOf(value));
        return this;
    }

    boolean shows() {
        return shows;
    }

    boolean asks() {
        return kind != null;
    }
}
