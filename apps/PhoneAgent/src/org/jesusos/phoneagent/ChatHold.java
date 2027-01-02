package org.jesusos.phoneagent;

/**
 * Ties a task to the chat that started it until its first app opens. T3 Code has to stay in front.
 * The Quick Chat card leaves the screen as soon as the task has begun, so then the app that it
 * floated over has to stay in front instead. No Android code.
 */
final class ChatHold {
    private final int chat;
    final boolean card;

    /** The app under the card, or -1 while the card hides it. Then the first to show counts. */
    private int app;

    ChatHold(int chat, boolean card, int app) {
        this.chat = chat;
        this.card = card;
        this.app = app;
    }

    /** Takes the chat and the app that are in front now, or -1 for either. */
    boolean holds(int chat, int app) {
        if (chat >= 0 && chat == this.chat) return true;
        if (!card || app < 0) return false;
        if (this.app < 0) this.app = app;
        return app == this.app;
    }
}
