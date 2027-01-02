/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.design;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * The cross of squares. {@link #setFilled} empties it and fills it from the bottom. It is
 * decoration, so say what it means in text next to it.
 */
public final class CrossView extends View {
    /** Space between squares, as a share of one square. */
    private static final float GAP = 0.22f;

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int mColor;
    private int mFilled = Squares.CROSS_SQUARES;

    public CrossView(Context context) {
        this(context, null);
    }

    public CrossView(Context context, AttributeSet attrs) {
        super(context, attrs);
        TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.CrossView);
        mColor = a.getColor(R.styleable.CrossView_josColor, context.getColor(R.color.jos_accent));
        setFilled(a.getFraction(R.styleable.CrossView_josFilled, 1, 1, 1));
        a.recycle();
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setColor(int color) {
        mColor = color;
        invalidate();
    }

    /** From 0, only outlines, to 1, a solid cross. */
    public void setFilled(float fraction) {
        int filled = Squares.filled(fraction, Squares.CROSS_SQUARES);
        if (filled == mFilled) return;
        mFilled = filled;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        // Take the largest cross that fits. Without limits, use the square size of the controls.
        float side = getResources().getDimension(R.dimen.jos_square);
        boolean freeWidth = MeasureSpec.getMode(widthSpec) == MeasureSpec.UNSPECIFIED;
        boolean freeHeight = MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED;
        if (!freeWidth || !freeHeight) {
            side = side(freeWidth ? Integer.MAX_VALUE : MeasureSpec.getSize(widthSpec),
                    freeHeight ? Integer.MAX_VALUE : MeasureSpec.getSize(heightSpec));
        }
        setMeasuredDimension(
                resolveSize((int) Math.ceil(side * span(Squares.CROSS_COLUMNS)), widthSpec),
                resolveSize((int) Math.ceil(side * span(Squares.CROSS_ROWS)), heightSpec));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float side = side(getWidth(), getHeight());
        float pitch = side * (1 + GAP);
        float left = (getWidth() - side * span(Squares.CROSS_COLUMNS)) / 2;
        float top = (getHeight() - side * span(Squares.CROSS_ROWS)) / 2;
        float stroke = Math.max(getResources().getDimension(R.dimen.jos_border), side / 12);
        for (int row = 0; row < Squares.CROSS_ROWS; row++) {
            for (int column = 0; column < Squares.CROSS_COLUMNS; column++) {
                if (!Squares.inCross(row, column)) continue;
                boolean filled = Squares.crossOrder(row, column) < mFilled;
                SquaresDrawable.drawSquare(canvas, mPaint, left + column * pitch,
                        top + row * pitch, side, filled, mColor, stroke);
            }
        }
    }

    private static float span(int squares) {
        return squares + (squares - 1) * GAP;
    }

    private static float side(int width, int height) {
        return Math.min(width / span(Squares.CROSS_COLUMNS), height / span(Squares.CROSS_ROWS));
    }
}
