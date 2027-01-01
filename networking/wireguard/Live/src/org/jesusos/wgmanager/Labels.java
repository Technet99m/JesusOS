package org.jesusos.wgmanager;

import java.util.Locale;

/** Short text for names, sizes and ages. */
final class Labels {
    static final int NAME_LIMIT = 32;
    private static final String[] UNITS = {"B", "KB", "MB", "GB", "TB", "PB", "EB"};

    private Labels() {}

    /** One visible line without control or direction characters. Empty if nothing is left. */
    static String name(String input) {
        StringBuilder out = new StringBuilder();
        boolean space = false;
        for (int i = 0, c; i < input.length(); i += Character.charCount(c)) {
            c = input.codePointAt(i);
            int type = Character.getType(c);
            if (Character.isWhitespace(c)
                    || Character.isSpaceChar(c)
                    || type == Character.CONTROL
                    || type == Character.FORMAT
                    || type == Character.SURROGATE) {
                space = true;
                continue;
            }
            boolean gap = space && out.length() > 0;
            if (out.length() + (gap ? 1 : 0) + Character.charCount(c) > NAME_LIMIT) break;
            if (gap) out.append(' ');
            space = false;
            out.appendCodePoint(c);
        }
        return out.toString();
    }

    /** Decimal units, as Android shows data use. */
    static String bytes(long count) {
        double value = count;
        int unit = 0;
        while (value >= 999.5 && unit < UNITS.length - 1) {
            value /= 1000;
            unit++;
        }
        String format = unit > 0 && value < 9.95 ? "%.1f %s" : "%.0f %s";
        return String.format(Locale.ROOT, format, value, UNITS[unit]);
    }

    /** Whole units, rounded down. A clock set back never gives a negative age. */
    static String age(long seconds) {
        if (seconds < 60) return Math.max(0, seconds) + "s";
        if (seconds < 3600) return seconds / 60 + "m";
        if (seconds < 86400) return seconds / 3600 + "h";
        return seconds / 86400 + "d";
    }
}
