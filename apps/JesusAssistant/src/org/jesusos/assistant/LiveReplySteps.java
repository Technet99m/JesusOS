package org.jesusos.assistant;

/**
 * How much of a conversation is on screen, and what the next step up, down or back is. One step
 * never skips another, and none of them ends a conversation. No Android code.
 */
final class LiveReplySteps {
    enum Place {
        /** Only the mark in the status bar. */
        CHIP,
        /** The user minimized it. A small tab stays at the edge of the screen. */
        TAB,
        CARD
    }

    private Place place = Place.CHIP;
    private boolean writing, full, held;
    private boolean pendingSheet;

    /** Only the current, still-unfocused prompt may transfer to a dialog, once. */
    boolean requestSheet(boolean focused) {
        if (!writing() || focused || pendingSheet) return false;
        pendingSheet = true;
        return true;
    }

    boolean pendingSheet() {
        return pendingSheet;
    }

    boolean takeSheet() {
        boolean ready = pendingSheet && writing();
        pendingSheet = false;
        return ready;
    }

    Place place() {
        return place;
    }

    boolean card() {
        return place == Place.CARD;
    }

    /** Whether the message field is open. */
    boolean writing() {
        return card() && writing;
    }

    /** Whether the card shows the whole conversation, with or without the message field. */
    boolean full() {
        return card() && full;
    }

    /**
     * Whether the user is busy with the card, so that Back belongs to it. A small card that opened
     * by itself, or that the user has turned away from, leaves Back and the keyboard to the app.
     */
    boolean held() {
        return card() && (writing || full || held);
    }

    /** The user touched the app. */
    void leave() {
        held = false;
    }

    /** A new prompt over an app. */
    void ask() {
        pendingSheet = false;
        place = Place.CARD;
        writing = true;
        full = false;
    }

    /** Opens the message field below what is already shown. */
    void write() {
        place = Place.CARD;
        writing = true;
    }

    void sent() {
        pendingSheet = false;
        writing = false;
        held = false;
    }

    /** Brings the card back the way it was left. The message field opens with a tap. */
    void restore() {
        pendingSheet = false;
        place = Place.CARD;
        writing = false;
        held = true;
    }

    /** The card reports something by itself, so it stays small. */
    void raise() {
        restore();
        full = false;
        held = false;
    }

    /** Out of the way for another screen, or after the conversation was closed. */
    void fold() {
        pendingSheet = false;
        held = false;
        place = Place.CHIP;
        writing = false;
        full = false;
    }

    /** Nothing is left to return to without a conversation. */
    void minimize(boolean conversation) {
        held = false;
        writing = false;
        place = conversation ? Place.TAB : Place.CHIP;
        full &= conversation;
    }

    /** Swipe up, or the button. Also works while the user writes. */
    boolean up(boolean conversation) {
        if (!card() || full || !conversation) return false;
        full = true;
        return true;
    }

    /** Swipe down: from the whole conversation to the small card, then to the tab. */
    void down(boolean conversation) {
        if (full()) {
            full = false;
            held = true;
        } else minimize(conversation);
    }

    /**
     * Back, once the keyboard is closed. Leaves the message field, then the whole conversation,
     * then the small card. Returns false if Back belongs to the app.
     */
    boolean back(boolean conversation) {
        if (!held()) return false;
        if (writing && conversation) {
            writing = false;
            held = true;
        } else down(conversation);
        return true;
    }
}
