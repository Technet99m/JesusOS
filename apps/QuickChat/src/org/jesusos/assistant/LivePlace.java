package org.jesusos.assistant;

import java.util.function.BooleanSupplier;

/** Where the line of minimized chats is while a keyboard may be open. No Android code. */
enum LivePlace {
    /** At the bottom of the screen, where apps leave room for it. */
    BOTTOM,
    /**
     * Just below the status bar. Chat apps have the field and its Send button right above the
     * keyboard, and those must stay free.
     */
    TOP,
    /** Neither seen nor touched. Apps keep its room, so nothing jumps when it comes back. */
    AWAY;

    /**
     * The user who is typing needs the keys more than the chats. Undo is different. It belongs to
     * the text just put into that app, and it is gone after a few seconds.
     */
    static LivePlace of(boolean keyboard, boolean undo) {
        if (!keyboard) return BOTTOM;
        return undo ? TOP : AWAY;
    }

    /**
     * Where the line goes from here. While a tap on Undo is {@code pending}, it stays, so that it
     * takes a second tap. Moving would also leave a guard, and Phone Use would refuse the edit.
     */
    LivePlace next(boolean keyboard, boolean undo, boolean pending) {
        return pending ? this : of(keyboard, undo);
    }

    /**
     * Whether the line lets go of a part of the app by going there. A tap meant for Undo may be on
     * its way.
     */
    boolean uncovers(LivePlace next) {
        return this == TOP && next != TOP;
    }

    /**
     * Ends the time for Undo. With the last chat, the line goes away without changing its place
     * first, so {@code guard} has to cover where it was. A line that stays does that itself when it
     * moves. Hiding the line to take the text back must not leave a guard, because Phone Use refuses
     * an app with another window over it.
     */
    static void expire(Runnable end, BooleanSupplier shown, Runnable guard) {
        end.run();
        if (!shown.getAsBoolean()) guard.run();
    }
}
