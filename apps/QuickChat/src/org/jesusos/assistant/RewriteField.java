package org.jesusos.assistant;

/**
 * Whether Phone Use found the selection that a rewrite starts from. Anything but that exact text is
 * refused. Only the look itself is repeated, never an edit.
 */
final class RewriteField {
    enum Next {
        REPLACE,
        AGAIN,
        COPY
    }

    /** No new look starts later than this. The user can be somewhere else by then. */
    static final long LOOK_MS = 1_500;

    /** A look that began in time may still finish. The prompt never waits longer. */
    static final long WAIT_MS = 2_500;

    static final long PAUSE_MS = 250;
    private static final int LOOKS = 3;

    private RewriteField() {}

    /** Checked when a look really starts, which a busy main thread can delay. */
    static boolean mayLook(long since) {
        return since <= LOOK_MS;
    }

    /** The time counts from when the app got its focus back. {@code state} is Phone Use's reply. */
    static Next next(LiveReplySource found, String state, String text, int looks, long since) {
        if (since > WAIT_MS) return Next.COPY;
        if (found.field != null && text.equals(found.excerpt)) return Next.REPLACE;
        // The app still moves for a moment: its keyboard returns and the text menu closes. Every
        // other reply is about the field itself, and another look would not make it safer.
        boolean moving = "protected".equals(state) || "busy".equals(state);
        return moving && looks < LOOKS && mayLook(since + PAUSE_MS) ? Next.AGAIN : Next.COPY;
    }
}
