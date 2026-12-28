/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.fetch;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.DisplayMetrics;

/** Dot graphs and meters, as terminal monitors draw them. */
final class Graph {
    private static final float DOT = 2f, PITCH = 3.5f;

    private Graph() {}

    /** Readings that fit in this width, one per column. */
    static int columns(float widthDp) {
        return Math.max(1, (int) ((widthDp + PITCH - DOT) / PITCH));
    }

    /**
     * @param values 0 to 1, or NaN for no reading
     * @param colors from the lowest to the highest row
     * @param down whether the graph hangs from its top edge
     */
    static Bitmap area(
            DisplayMetrics metrics, float[] values, float heightDp, boolean down, int... colors) {
        int rows = columns(heightDp);
        Dots dots = new Dots(metrics, values.length, rows);
        for (int x = 0; x < values.length; x++) {
            if (Float.isNaN(values[x])) continue;
            int lit = Math.round(Math.max(0, Math.min(1, values[x])) * rows);
            // A reading of nothing is still a reading.
            if (lit == 0) dots.draw(x, down ? 0 : rows - 1, dim(colors[0]));
            for (int y = 0; y < lit; y++)
                dots.draw(x, down ? y : rows - 1 - y, mix(colors, y / Math.max(1f, rows - 1f)));
        }
        return dots.bitmap;
    }

    static Bitmap meter(DisplayMetrics metrics, float widthDp, float share, int color, int empty) {
        int columns = columns(widthDp);
        Dots dots = new Dots(metrics, columns, 2);
        int lit = share > 0 ? Math.max(1, Math.round(Math.min(1, share) * columns)) : 0;
        for (int x = 0; x < columns; x++)
            for (int y = 0; y < 2; y++) dots.draw(x, y, x < lit ? color : empty);
        return dots.bitmap;
    }

    private static int dim(int color) {
        return Color.argb(110, Color.red(color), Color.green(color), Color.blue(color));
    }

    private static int mix(int[] colors, float at) {
        float place = at * (colors.length - 1);
        int low = Math.min((int) place, colors.length - 1);
        int high = Math.min(low + 1, colors.length - 1);
        float rest = place - low;
        return Color.rgb(
                Math.round(Color.red(colors[low]) * (1 - rest) + Color.red(colors[high]) * rest),
                Math.round(
                        Color.green(colors[low]) * (1 - rest) + Color.green(colors[high]) * rest),
                Math.round(Color.blue(colors[low]) * (1 - rest) + Color.blue(colors[high]) * rest));
    }

    /** Whole pixels, so every dot has the same size and sharp edges. */
    private static final class Dots {
        private final int dot, pitch;
        private final Paint paint = new Paint();
        private final Canvas canvas;
        final Bitmap bitmap;

        Dots(DisplayMetrics metrics, int columns, int rows) {
            dot = Math.max(1, Math.round(DOT * metrics.density));
            pitch = Math.max(dot + 1, (int) (PITCH * metrics.density));
            bitmap =
                    Bitmap.createBitmap(
                            metrics,
                            (columns - 1) * pitch + dot,
                            (rows - 1) * pitch + dot,
                            Bitmap.Config.ARGB_8888);
            canvas = new Canvas(bitmap);
        }

        void draw(int x, int y, int color) {
            paint.setColor(color);
            canvas.drawRect(x * pitch, y * pitch, x * pitch + dot, y * pitch + dot, paint);
        }
    }
}
