package org.jesusos.assistant;

import java.util.ArrayList;
import java.util.List;

/** Compares two short texts line by line, as {@code git diff} shows them. No Android code. */
final class LiveDiff {
    static final class Line {
        /** '-', '+' or ' '. */
        final char sign;

        final String text;

        Line(char sign, String text) {
            this.sign = sign;
            this.text = text;
        }
    }

    private LiveDiff() {}

    static List<Line> of(String before, String after) {
        String[] a = before.split("\n", -1), b = after.split("\n", -1);
        // A rewrite has at most 2,000 characters on each side, so the table stays small.
        int[][] same = new int[a.length + 1][b.length + 1];
        for (int i = a.length - 1; i >= 0; i--)
            for (int j = b.length - 1; j >= 0; j--)
                same[i][j] =
                        a[i].equals(b[j])
                                ? same[i + 1][j + 1] + 1
                                : Math.max(same[i + 1][j], same[i][j + 1]);
        List<Line> out = new ArrayList<>();
        int i = 0, j = 0;
        while (i < a.length || j < b.length) {
            if (i < a.length && j < b.length && a[i].equals(b[j])) {
                out.add(new Line(' ', a[i++]));
                j++;
            } else if (i < a.length && (j == b.length || same[i + 1][j] >= same[i][j + 1])) {
                out.add(new Line('-', a[i++]));
            } else {
                out.add(new Line('+', b[j++]));
            }
        }
        return out;
    }
}
