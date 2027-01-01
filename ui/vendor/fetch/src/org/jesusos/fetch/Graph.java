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
import java.util.function.IntFunction;

/** Graphs and meters made of squares, like the cross. */
final class Graph {
    // Space between squares as a share of one, as in the cross
    private static final float GAP = .22f;
    // Squares and the space after them, in dp. Small graphs get small squares to keep some detail.
    private static final float LEAST = 3.5f, MOST = 11.5f, METER = 7.3f;

    private Graph() {}

    /**
     * @param past has one reading, from 0 to 1, for each column, or NaN for none
     * @param rows wanted, if the squares don't get too small or large for that
     * @param down whether the graph hangs from its top edge
     */
    static Bitmap area(
            DisplayMetrics metrics,
            IntFunction<float[]> past,
            float widthDp,
            float heightDp,
            int rows,
            boolean down,
            int color) {
        float pitch = Math.max(LEAST, Math.min(MOST, heightDp / rows));
        Squares squares = new Squares(metrics, widthDp, heightDp, pitch);
        float[] values = past.apply(squares.columns);
        for (int x = 0; x < values.length; x++) {
            if (Float.isNaN(values[x])) continue;
            int lit = Math.round(Math.max(0, Math.min(1, values[x])) * squares.rows);
            // A reading of nothing is still a reading.
            if (lit == 0) squares.fill(x, down ? 0 : squares.rows - 1, dim(color));
            for (int y = 0; y < lit; y++) squares.fill(x, down ? y : squares.rows - 1 - y, color);
        }
        return squares.bitmap;
    }

    static Bitmap meter(DisplayMetrics metrics, float widthDp, float share, int color, int empty) {
        Squares squares = new Squares(metrics, widthDp, METER, METER);
        int lit = share > 0 ? Math.max(1, Math.round(Math.min(1, share) * squares.columns)) : 0;
        for (int x = 0; x < squares.columns; x++) {
            if (x < lit) squares.fill(x, 0, color);
            else squares.outline(x, 0, empty);
        }
        return squares.bitmap;
    }

    private static int dim(int color) {
        return Color.argb(110, Color.red(color), Color.green(color), Color.blue(color));
    }

    /** Whole pixels, so every square has the same size and sharp edges. */
    private static final class Squares {
        final int columns, rows;
        final Bitmap bitmap;
        private final int side, pitch, stroke;
        private final Paint paint = new Paint();
        private final Canvas canvas;

        Squares(DisplayMetrics metrics, float widthDp, float heightDp, float pitchDp) {
            int width = Math.max(1, (int) (widthDp * metrics.density));
            int height = Math.max(1, (int) (heightDp * metrics.density));
            pitch = fill(width, Math.max(3, Math.round(pitchDp * metrics.density)));
            int gap = gap(pitch);
            side = pitch - gap;
            stroke = Math.max(1, Math.round(metrics.density * .6f));
            columns = Math.max(1, (width + gap) / pitch);
            rows = Math.max(1, (height + gap) / pitch);
            bitmap =
                    Bitmap.createBitmap(
                            metrics,
                            columns * pitch - gap,
                            rows * pitch - gap,
                            Bitmap.Config.ARGB_8888);
            canvas = new Canvas(bitmap);
        }

        private static int gap(int pitch) {
            return Math.max(1, Math.round(pitch * GAP / (1 + GAP)));
        }

        /** The pitch, or up to a tenth less, that leaves the least space at the side. */
        private static int fill(int width, int pitch) {
            int best = pitch;
            for (int p = pitch; p >= Math.max(3, Math.round(pitch * .9f)); p--)
                if ((width + gap(p)) % p < (width + gap(best)) % best) best = p;
            return best;
        }

        void fill(int x, int y, int color) {
            paint.setColor(color);
            canvas.drawRect(x * pitch, y * pitch, x * pitch + side, y * pitch + side, paint);
        }

        void outline(int x, int y, int color) {
            paint.setColor(color);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(stroke);
            float in = stroke / 2f;
            canvas.drawRect(
                    x * pitch + in,
                    y * pitch + in,
                    x * pitch + side - in,
                    y * pitch + side - in,
                    paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }
}
