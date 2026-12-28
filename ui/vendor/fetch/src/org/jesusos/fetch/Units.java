/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import java.util.Locale;

/** Short, fixed-width texts for sizes and rates. Has no Android dependency. */
final class Units {
    private static final String[] NAMES = {"B", "KiB", "MiB", "GiB", "TiB"};

    private Units() {}

    /** For example 512 B, 84 KiB, 1.2 MiB. Never more than three digits. */
    static String size(long bytes) {
        double value = Math.max(0, bytes);
        int unit = 0;
        while (value >= 999.5 && unit < NAMES.length - 1) {
            value /= 1024;
            unit++;
        }
        // 9.96 would round to 10.0
        boolean fraction = unit > 0 && value < 9.95;
        return String.format(
                Locale.getDefault(), fraction ? "%.1f %s" : "%.0f %s", value, NAMES[unit]);
    }

    static String rate(float bytesPerSecond) {
        return size((long) bytesPerSecond) + "/s";
    }

    /** The same with a one-letter unit: 1.2M instead of 1.2 MiB. */
    static String brief(String size) {
        return size.replaceAll(" ([KMGT])iB", "$1").replaceAll(" B", "B");
    }

    /** For example 3.10 / 5.76 GiB, or 3.1/5.8G if there is little room. */
    static String of(long used, long total, boolean room) {
        double gib = 1L << 30;
        return String.format(
                Locale.getDefault(),
                room ? "%.2f / %.2f GiB" : "%.1f/%.1fG",
                used / gib,
                total / gib);
    }

    static int percent(long part, long whole) {
        return whole <= 0 ? 0 : (int) Math.round(100.0 * Math.max(0, part) / whole);
    }

    /** Drops the build suffix: 6.12.18-android16-5-g1234 becomes 6.12.18. */
    static String kernel(String release) {
        int dash = release.indexOf('-');
        return dash > 0 ? release.substring(0, dash) : release;
    }

    /** The first text that fits, or the last one. */
    static String fit(int room, String... longestFirst) {
        for (String text : longestFirst) if (text.length() <= room) return text;
        return longestFirst[longestFirst.length - 1];
    }
}
