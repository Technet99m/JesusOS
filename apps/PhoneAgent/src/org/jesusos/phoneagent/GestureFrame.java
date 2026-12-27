package org.jesusos.phoneagent;

import java.util.Arrays;

/** The masked pixels sent with one decision. Coordinates use the tool's 0..1000 scale. */
final class GestureFrame {
    private final int width, height;
    private final int[] pixels;

    GestureFrame(int width, int height, int[] pixels) {
        this.width = width;
        this.height = height;
        this.pixels = pixels;
    }

    // Compare the entire gesture rectangle plus room around the control. An unrelated
    // blinking caret or loading indicator should not prevent a tap elsewhere.
    boolean matches(GestureFrame other, int x, int y, int x2, int y2) {
        if (other == null
                || width != other.width
                || height != other.height
                || Math.min(x, x2) < 0
                || Math.max(x, x2) > 1000
                || Math.min(y, y2) < 0
                || Math.max(y, y2) > 1000) return false;
        int margin = 32;
        int left = Math.max(0, Math.min(x, x2) * width / 1000 - margin);
        int right = Math.min(width, Math.max(x, x2) * width / 1000 + margin + 1);
        int top = Math.max(0, Math.min(y, y2) * height / 1000 - margin);
        int bottom = Math.min(height, Math.max(y, y2) * height / 1000 + margin + 1);
        for (int row = top; row < bottom; row++) {
            int start = row * width + left, end = row * width + right;
            if (!Arrays.equals(pixels, start, end, other.pixels, start, end)) return false;
        }
        return true;
    }
}
