package org.jesusos.phoneagent;

/**
 * What the user has just allowed Phone Use to do. It fits one action on a screen that still says the
 * same, in the same window with the same {@link Surroundings}, and the next action ends it either
 * way. So a second, identical action asks again. No Android code.
 */
final class Permit {
    private static final long LIMIT_MS = 120_000;
    private AskFirst.Ask allowed;
    private Object decision;
    private String place;
    private long until;

    /** Only this decision of the model, which waited for the user. */
    void accept(AskFirst.Ask ask, Object decision, String place, long now) {
        allowed = ask;
        this.place = place;
        this.decision = decision;
        until = now + LIMIT_MS;
    }

    /**
     * The model's next decision, which has to send exactly the user's own wording. {@code place} is
     * everything around the message when the user was asked.
     */
    void edit(AskFirst.Ask ask, String text, String place, long now) {
        accept(ask.with(text), null, place, now);
    }

    void drop() {
        allowed = null;
        place = null;
        decision = null;
    }

    /** Whether the action may go ahead without a question. {@code ask} is null if it needs none. */
    boolean take(AskFirst.Ask ask, Object decision, String place, long now) {
        AskFirst.Ask yes = allowed;
        Object only = this.decision;
        String there = this.place;
        drop();
        return ask == null
                || yes != null
                        && yes.seen.equals(ask.seen)
                        && there != null
                        && there.equals(place)
                        && (only == null || only == decision)
                        && now < until;
    }
}
