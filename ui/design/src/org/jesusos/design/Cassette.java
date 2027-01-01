/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.design;

/** The squares of the cassette. Plain Java, so it runs in a host test. */
public final class Cassette {
    public static final char NONE = ' ';
    /** Outline of the shell and the trapezoid at the bottom */
    public static final char EDGE = '#';
    /** The shell itself */
    public static final char SHELL = '.';
    /** Frame of the window and the tape inside it */
    public static final char WINDOW = '+';
    public static final char REEL = 'o';
    /** The bar across a reel that shows it turning */
    public static final char SPOKE = '*';

    private static final String[] GRID = {
        " ####################### ",
        "#.......................#",
        "#..+++++++++++++++++++..#",
        "#..+                 +..#",
        "#..+  ooo       ooo  +..#",
        "#..+ o   o     o   o +..#",
        "#..+ o   o     o   o +..#",
        "#..+ o   o     o   o +..#",
        "#..+  ooo+++++++ooo  +..#",
        "#..+                 +..#",
        "#..+++++++++++++++++++..#",
        "#.......................#",
        "#......###########......#",
        "#.....#           #.....#",
        " ####################### ",
    };
    public static final int ROWS = GRID.length;
    public static final int COLUMNS = GRID[0].length();

    /** Centre square of each reel */
    static final int REEL_ROW = 6;
    static final int LEFT_REEL = 7;
    static final int RIGHT_REEL = 17;

    /** A bar through the centre, turning clockwise by an eighth. After four it looks the same. */
    private static final int[][] SPOKES = {{1, 0}, {1, -1}, {0, 1}, {1, 1}};
    public static final int FRAMES = SPOKES.length;

    private Cassette() {}

    /** What is at a square when the reels stand at {@code frame}. */
    public static char at(int row, int column, int frame) {
        int down = row - REEL_ROW;
        int right = column - (column < COLUMNS / 2 ? LEFT_REEL : RIGHT_REEL);
        if (Math.abs(down) <= 1 && Math.abs(right) <= 1) {
            int[] spoke = SPOKES[Math.floorMod(frame, FRAMES)];
            boolean along = down == spoke[0] && right == spoke[1];
            boolean opposite = down == -spoke[0] && right == -spoke[1];
            return along || opposite || (down == 0 && right == 0) ? SPOKE : NONE;
        }
        return GRID[row].charAt(column);
    }
}
