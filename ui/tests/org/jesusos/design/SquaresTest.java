/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.design;

import java.util.HashSet;
import java.util.Set;

/** Filled squares for sliders and the battery, and the order in which the cross fills. */
public final class SquaresTest {
    public static void main(String[] args) {
        filled(0, 10, 0);
        filled(0.001f, 10, 1); // quiet is not silent
        filled(0.7f, 10, 7);
        filled(1, 10, 10);
        filled(1.5f, 10, 10);
        filled(-1, 10, 0);
        filled(Float.NaN, 10, 0);
        filled(0.82f, 5, 4); // battery
        filled(0.15f, 5, 1);

        check(Squares.CROSS_SQUARES == 36, "36 squares");
        Set<Integer> orders = new HashSet<>();
        int lastRowMin = Integer.MAX_VALUE;
        for (int row = 0; row < Squares.CROSS_ROWS; row++) {
            int min = Integer.MAX_VALUE;
            int max = -1;
            for (int column = 0; column < Squares.CROSS_COLUMNS; column++) {
                if (!Squares.inCross(row, column)) continue;
                int order = Squares.crossOrder(row, column);
                check(orders.add(order), "each square fills once");
                min = Math.min(min, order);
                max = Math.max(max, order);
            }
            check(max < lastRowMin, "lower rows fill first");
            lastRowMin = min;
        }
        check(orders.size() == 36 && lastRowMin == 0, "fills completely");
        System.out.println("squares: sliders, battery and cross");
    }

    private static void filled(float fraction, int steps, int expected) {
        check(Squares.filled(fraction, steps) == expected, fraction + " of " + steps);
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
