/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.design;

/** The cassette keeps its shape, and turning changes nothing but the two reels. */
public final class CassetteTest {
    public static void main(String[] args) {
        int rows = Cassette.ROWS;
        int columns = Cassette.COLUMNS;
        check(columns == 25 && rows == 15, "25 by 15 squares");
        for (int row : new int[] {0, rows - 1}) {
            check(at(row, 0) == Cassette.NONE && at(row, columns - 1) == Cassette.NONE,
                    "round corners");
        }
        for (int row = 0; row < rows; row++) {
            for (int column = 0; column < columns; column++) {
                check(at(row, column) == at(row, columns - 1 - column), "both halves match");
            }
        }

        for (int frame = 0; frame < Cassette.FRAMES; frame++) {
            int moved = 0;
            int spokes = 0;
            for (int row = 0; row < rows; row++) {
                for (int column = 0; column < columns; column++) {
                    char now = Cassette.at(row, column, frame);
                    if (now == Cassette.SPOKE) spokes++;
                    if (now == Cassette.at(row, column, frame + 1)) continue;
                    moved++;
                    int centre = column < columns / 2 ? Cassette.LEFT_REEL : Cassette.RIGHT_REEL;
                    check(Math.abs(row - Cassette.REEL_ROW) <= 1
                            && Math.abs(column - centre) <= 1, "only the reels move");
                }
            }
            check(spokes == 6, "three squares across each reel");
            check(moved == 8, "both reels turn in every frame");
        }
        System.out.println("cassette: shape and turning reels");
    }

    private static char at(int row, int column) {
        return Cassette.at(row, column, 0);
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
