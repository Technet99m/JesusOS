package org.jesusos.assistant;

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
     * Whether the line lets go of a part of the app by going there. A tap meant for Undo may be on
     * its way.
     */
    boolean uncovers(LivePlace next) {
        return this == TOP && next != TOP;
    }
}
