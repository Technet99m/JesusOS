package org.jesusos.wgmanager;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

import java.util.Arrays;

/** Columns of squares, newest on the right. Dim for a quiet second, blank for an unknown one. */
public final class TrafficView extends View {
    private static final float SQUARE = 0.74f;

    private final Paint paint = new Paint();
    private int[] levels = {};
    private int rows = 5;

    public TrafficView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    void setRows(int count) {
        rows = count;
        requestLayout();
    }

    void show(int[] next) {
        if (Arrays.equals(levels, next)) return;
        levels = next;
        invalidate();
    }

    private float pitch(int width) {
        // Keep the graph low in landscape.
        return Math.min(
                width / (float) Traffic.COLUMNS, 20 * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        setMeasuredDimension(
                width, resolveSize((int) Math.ceil(pitch(width) * rows), heightSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float pitch = pitch(getWidth()), side = pitch * SQUARE;
        float left = (getWidth() - pitch * Traffic.COLUMNS + pitch - side) / 2;
        for (int column = 0; column < levels.length; column++) {
            if (levels[column] < 0) continue;
            paint.setColor(
                    getContext().getColor(levels[column] == 0 ? R.color.line : R.color.accent));
            for (int row = 0; row < Math.max(1, levels[column]); row++) {
                float x = left + column * pitch, bottom = getHeight() - row * pitch;
                canvas.drawRect(x, bottom - side, x + side, bottom, paint);
            }
        }
    }
}
