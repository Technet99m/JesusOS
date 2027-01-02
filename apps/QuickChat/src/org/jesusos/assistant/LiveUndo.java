package org.jesusos.assistant;

/**
 * Keeps the chat whose answer was just put into an app, for as long as the line offers Undo. Its
 * field handle goes with it, so nothing may close it earlier. No Android code.
 */
final class LiveUndo<C> {
    private C held;
    private boolean tapped;

    /** The chat that Undo belongs to, or null. */
    C held() {
        return held;
    }

    /** Returns the chat whose Undo this one ends, or null. */
    C offer(C next) {
        C old = held == next ? null : held;
        held = next;
        tapped = false;
        return old;
    }

    /** Undo was tapped. Only the first tap counts. The chat is still held until the edit starts. */
    boolean tap() {
        if (held == null || tapped) return false;
        tapped = true;
        return true;
    }

    /** Whether the Undo on offer was tapped. */
    boolean tapped() {
        return tapped;
    }

    /** The time is over, or the edit starts. Returns the chat that is no longer kept, or null. */
    C end() {
        C old = held;
        held = null;
        tapped = false;
        return old;
    }

    /** Whether a chat may go without a question, because its end was read and nothing needs it. */
    boolean releases(C chat, LiveReplyState state, boolean unsent, boolean editing) {
        return chat != held && state.settled() && state.seen && !unsent && !editing;
    }
}
