/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.design;

/** The numbers behind every square control. Plain Java, so it runs in a host test. */
public final class Squares {
    /** The cross, top row first. Its two-wide post and arms are the JesusOS mark. */
    private static final String[] CROSS = {
        "...##...",
        "...##...",
        "...##...",
        "########",
        "########",
        "...##...",
        "...##...",
        "...##...",
        "...##...",
        "...##...",
        "...##...",
        "...##...",
    };

    public static final int CROSS_ROWS = CROSS.length;
    public static final int CROSS_COLUMNS = CROSS[0].length();
    public static final int CROSS_SQUARES = count();

    private Squares() {}

    /**
     * How many of {@code steps} squares are filled. Anything above zero fills at least one, so
     * quiet sound or an almost empty battery never looks like none.
     */
    public static int filled(float fraction, int steps) {
        if (!(fraction > 0)) return 0;
        return Math.min(steps, Math.max(1, Math.round(fraction * steps)));
    }

    public static boolean inCross(int row, int column) {
        return CROSS[row].charAt(column) == '#';
    }

    /** Position of a cross square in the order it fills: bottom row first, left to right. */
    public static int crossOrder(int row, int column) {
        int order = 0;
        for (int r = CROSS_ROWS - 1; r >= row; r--) {
            for (int c = 0; c < CROSS_COLUMNS; c++) {
                if (r == row && c == column) return order;
                if (inCross(r, c)) order++;
            }
        }
        throw new IllegalArgumentException("Outside the cross");
    }

    private static int count() {
        int squares = 0;
        for (String row : CROSS) squares += (int) row.chars().filter(c -> c == '#').count();
        return squares;
    }
}
