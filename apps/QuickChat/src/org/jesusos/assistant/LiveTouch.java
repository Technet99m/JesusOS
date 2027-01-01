package org.jesusos.assistant;

/**
 * Decides for each touch on the line whether it belongs to the line or to the Undo button on it, so
 * that one touch never does both. No Android code.
 */
final class LiveTouch {
    private final float slop;
    private float fromX, fromY;
    private boolean button, taken;

    LiveTouch(float slop) {
        this.slop = slop;
    }

    void down(float x, float y, boolean onButton) {
        fromX = x;
        fromY = y;
        button = onButton;
        taken = false;
    }

    /** Whether the line takes the touch away from the button, which only a swipe up does. */
    boolean takes(float x, float y) {
        float up = fromY - y;
        if (button && up > slop && up >= Math.abs(x - fromX)) taken = true;
        return taken;
    }

    /** Whether a tap opens the chats. A tap on the button is only the button's. */
    boolean tap() {
        return !button;
    }

    /** Whether a swipe up shows all chats. */
    boolean swipe() {
        return !button || taken;
    }
}
