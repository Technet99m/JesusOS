/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.design;

import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.view.View;

import org.xmlpull.v1.XmlPullParser;

/**
 * A row or column of squares, filled up to the drawable level (0 to 10,000). As the progress
 * drawable of a {@code SeekBar} it makes a slider that keeps Android's touch, keyboard and
 * screen reader support.
 */
public final class SquaresDrawable extends Drawable {
    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private int mSteps = 10;
    private int mFilledColor;
    private int mEmptyColor;
    private float mSquare;
    private float mGap;
    private float mStroke;
    private boolean mVertical;

    /** For inflation from XML. */
    public SquaresDrawable() {}

    public SquaresDrawable(int steps, boolean vertical, float square, float gap, float stroke) {
        mSteps = steps;
        mVertical = vertical;
        mSquare = square;
        mGap = gap;
        mStroke = stroke;
    }

    public void setColors(int filled, int empty) {
        mFilledColor = filled;
        mEmptyColor = empty;
        invalidateSelf();
    }

    @Override
    public void inflate(Resources resources, XmlPullParser parser, AttributeSet attrs,
            Resources.Theme theme) {
        TypedArray a = theme == null
                ? resources.obtainAttributes(attrs, R.styleable.JosSquares)
                : theme.obtainStyledAttributes(attrs, R.styleable.JosSquares, 0, 0);
        mSteps = Math.max(1, a.getInt(R.styleable.JosSquares_josSteps, mSteps));
        mVertical = a.getBoolean(R.styleable.JosSquares_josVertical, mVertical);
        mFilledColor = a.getColor(R.styleable.JosSquares_josFilledColor,
                resources.getColor(R.color.jos_accent, theme));
        mEmptyColor = a.getColor(R.styleable.JosSquares_josEmptyColor,
                resources.getColor(R.color.jos_border, theme));
        a.recycle();
        mSquare = resources.getDimension(R.dimen.jos_square);
        mGap = resources.getDimension(R.dimen.jos_square_gap);
        mStroke = resources.getDimension(R.dimen.jos_border);
    }

    @Override
    public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float length = mVertical ? bounds.height() : bounds.width();
        float across = mVertical ? bounds.width() : bounds.height();
        // Spread over the whole length, so a touch on a square means that square.
        float pitch = length / mSteps;
        float side = Math.min(Math.min(mSquare, across), pitch * mSquare / (mSquare + mGap));
        boolean fromEnd = mVertical || getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        int filled = Squares.filled(getLevel() / 10_000f, mSteps);
        for (int i = 0; i < mSteps; i++) {
            float centre = (fromEnd ? mSteps - 1 - i : i) * pitch + pitch / 2;
            float x = mVertical ? bounds.exactCenterX() : bounds.left + centre;
            float y = mVertical ? bounds.top + centre : bounds.exactCenterY();
            drawSquare(canvas, mPaint, x - side / 2, y - side / 2, side, i < filled,
                    i < filled ? mFilledColor : mEmptyColor, mStroke);
        }
    }

    /** One square. An empty one keeps its outline inside the same edges as a filled one. */
    static void drawSquare(Canvas canvas, Paint paint, float left, float top, float side,
            boolean filled, int color, float stroke) {
        // Keep the alpha and colour filter the owner set on the paint.
        int alpha = paint.getAlpha();
        paint.setColor(color);
        paint.setAlpha(paint.getAlpha() * alpha / 255);
        paint.setStyle(filled ? Paint.Style.FILL : Paint.Style.STROKE);
        paint.setStrokeWidth(stroke);
        float inset = filled ? 0 : stroke / 2;
        canvas.drawRect(left + inset, top + inset, left + side - inset, top + side - inset, paint);
        paint.setAlpha(alpha);
    }

    @Override
    protected boolean onLevelChange(int level) {
        invalidateSelf();
        return true;
    }

    @Override
    public boolean onLayoutDirectionChanged(int direction) {
        return !mVertical;
    }

    @Override
    public int getIntrinsicWidth() {
        return Math.round(mVertical ? mSquare : mSteps * (mSquare + mGap));
    }

    @Override
    public int getIntrinsicHeight() {
        return Math.round(mVertical ? mSteps * (mSquare + mGap) : mSquare);
    }

    @Override
    public void setAlpha(int alpha) {
        mPaint.setAlpha(alpha);
        invalidateSelf();
    }

    @Override
    public void setColorFilter(ColorFilter filter) {
        mPaint.setColorFilter(filter);
        invalidateSelf();
    }

    @Override
    @SuppressWarnings("deprecation") // Still abstract in Drawable
    public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
    }
}
