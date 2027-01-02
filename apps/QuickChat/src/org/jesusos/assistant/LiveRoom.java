package org.jesusos.assistant;

/** How much of the screen the floating card may take. */
final class LiveRoom {
    /** Below this height, in dp, a keyboard leaves no room for the whole card, as in landscape. */
    private static final int SHALLOW = 480;

    private LiveRoom() {}

    static boolean shallow(float heightDp) {
        return heightDp < SHALLOW;
    }

    /**
     * Whether the card can show only the answer and its buttons. Its handle and the question would
     * take all the room between the status bar and the keyboard.
     */
    static boolean tight(float heightDp, boolean typing, boolean writing, boolean full) {
        return shallow(heightDp) && typing && !writing && !full;
    }

    /** Whether a text of this height is visible without scrolling. */
    static boolean whole(int content, int room) {
        return content > 0 && content <= room;
    }

    /** The share of the screen's height. */
    static float share(
            boolean landscape, boolean asking, boolean tight, boolean typing, boolean noted) {
        // What the user agrees to has to be readable. So has an answer.
        if (asking || tight) return .6f;
        // The user is typing in the app. Leave its text field visible.
        if (typing) return noted ? .3f : .25f;
        return landscape ? .6f : .4f;
    }
}
