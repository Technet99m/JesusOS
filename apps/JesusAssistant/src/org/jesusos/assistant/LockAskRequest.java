package org.jesusos.assistant;

/**
 * One question typed over the lock screen, from the first key to the answer. Lives only in memory
 * and moves between activity instances on a configuration change. Main thread only. Times are
 * elapsed realtime.
 */
final class LockAskRequest {
    static final int MAX_QUESTION = 4000; // Same as maxLength in the layout.
    static final long IDLE_MS = 120_000;
    static final long UNLOCK_MS = 30_000;

    enum State {
        EDITING,
        /** Submitted. Nothing has left this class. */
        UNLOCKING,
        /** The question was handed over. It can't be taken again. */
        SENT,
        ANSWERED,
        CLOSED
    }

    private State state = State.EDITING;
    private String question = "", answer = "";
    private long deadline;
    private int attempt;
    private Runnable cancel;

    LockAskRequest(long now) {
        deadline = now + IDLE_MS;
    }

    State state() {
        return state;
    }

    String question() {
        return question;
    }

    String answer() {
        return answer;
    }

    /** Identifies one unlock attempt, so a late callback can't affect the next. */
    int attempt() {
        return attempt;
    }

    void edit(String text, long now) {
        if (state != State.EDITING) return;
        question = text;
        deadline = now + IDLE_MS;
    }

    /** Returns false for a blank question or a repeated tap. */
    boolean submit(long now) {
        if (state != State.EDITING || expired(now) || question.trim().isEmpty()) return false;
        state = State.UNLOCKING;
        deadline = now + UNLOCK_MS;
        attempt++;
        return true;
    }

    boolean waiting(int attempt) {
        return state == State.UNLOCKING && this.attempt == attempt;
    }

    /** The phone stayed locked. Keeps the text for another try. */
    boolean release(int attempt, long now) {
        if (!waiting(attempt)) return false;
        state = State.EDITING;
        deadline = now + IDLE_MS;
        return true;
    }

    /** Milliseconds until the unsent text must be dropped, or -1 if it no longer expires. */
    long remaining(long now) {
        if (state != State.EDITING && state != State.UNLOCKING) return -1;
        return Math.max(0, deadline - now);
    }

    boolean expired(long now) {
        return remaining(now) == 0;
    }

    /** Hands over the question once. The caller must have checked that the phone is unlocked. */
    String take(long now) {
        if (state != State.UNLOCKING || expired(now)) return null;
        state = State.SENT;
        return question.trim();
    }

    /** The answer or a close can arrive before the handoff returns its cancel. */
    void started(Runnable cancel) {
        if (state == State.SENT) this.cancel = cancel;
        else if (state == State.CLOSED && cancel != null) cancel.run();
    }

    /** Accepts only the first answer. */
    boolean answered(String text) {
        if (state != State.SENT) return false;
        state = State.ANSWERED;
        answer = text == null ? "" : text;
        cancel = null;
        return true;
    }

    /** Forgets all text and cancels unfinished work. Safe to repeat. */
    void close() {
        if (state == State.CLOSED) return;
        state = State.CLOSED;
        question = answer = "";
        Runnable running = cancel;
        cancel = null;
        if (running != null) running.run();
    }
}
