/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package com.android.documentsui.places;

import org.jesusos.design.Squares;

/** The squares in Files show the share of used storage, and never turn a failed reading into 0. */
public final class UsageTest {
    public static void main(String[] args) {
        Usage usage = new Usage(new long[] {24, 1, 0, Usage.UNKNOWN, 90}, 60);
        share(usage, 0, 0.4f, 4);
        share(usage, 1, 1 / 60f, 1); // anything above zero fills a square
        share(usage, 2, 0, 0);
        check(usage.getBytes(3) == Usage.UNKNOWN && !usage.hasShare(3), "a failed reading is unknown");
        share(usage, 4, 1, 10); // MediaStore can lag behind a deletion

        Usage noTotal = new Usage(new long[] {24}, Usage.UNKNOWN);
        check(noTotal.getBytes(0) == 24 && !noTotal.hasShare(0), "a size without a total has no share");
        check(!new Usage(new long[] {0}, 0).hasShare(0), "no share of nothing");
        System.out.println("places usage ok");
    }

    private static void share(Usage usage, int place, float share, int squares) {
        check(usage.hasShare(place), "place " + place + " has a share");
        check(Math.abs(usage.getShare(place) - share) < 1e-6, "share of place " + place);
        check(Squares.filled(usage.getShare(place), 10) == squares, "squares of place " + place);
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
}
