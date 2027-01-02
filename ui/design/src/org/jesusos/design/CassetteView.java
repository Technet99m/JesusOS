/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.design;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;

/**
 * A cassette of squares whose reels turn while {@link #setPlaying} is on. It redraws only while
 * someone can see it turn. It is decoration, so the play button has to say what is happening.
 */
public final class CassetteView extends View {
    /** Space between squares, as a share of one square. */
    private static final float GAP = 0.22f;
    private static final long FRAME_MILLIS = 150;

    private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Runnable mTurn = this::turn;
    private final int mAccent;
    private final int mMuted;
    private final int mShell;
    private final int mText;
    private int mFrame;
    private boolean mPlaying;
    private boolean mShown;

    public CassetteView(Context context) {
        this(context, null);
    }

    public CassetteView(Context context, AttributeSet attrs) {
        super(context, attrs);
        mAccent = context.getColor(R.color.jos_accent);
        mMuted = context.getColor(R.color.jos_text_muted);
        mShell = context.getColor(R.color.jos_border);
        mText = context.getColor(R.color.jos_text);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    public void setPlaying(boolean playing) {
        if (playing == mPlaying) return;
        mPlaying = playing;
        schedule();
    }

    @Override
    public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        mShown = isVisible;
        schedule();
    }

    @Override
    protected void onDetachedFromWindow() {
        mShown = false;
        schedule();
        super.onDetachedFromWindow();
    }

    /** Never more than one turn waiting, and none while paused, hidden or without animations. */
    private void schedule() {
        removeCallbacks(mTurn);
        if (mPlaying && mShown && ValueAnimator.areAnimatorsEnabled()) {
            postDelayed(mTurn, FRAME_MILLIS);
        }
    }

    private void turn() {
        mFrame = (mFrame + 1) % Cassette.FRAMES;
        invalidate();
        schedule();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float side = Math.min(getWidth() / span(Cassette.COLUMNS),
                getHeight() / span(Cassette.ROWS));
        float pitch = side * (1 + GAP);
        float left = (getWidth() - side * span(Cassette.COLUMNS)) / 2;
        float top = (getHeight() - side * span(Cassette.ROWS)) / 2;
        for (int row = 0; row < Cassette.ROWS; row++) {
            for (int column = 0; column < Cassette.COLUMNS; column++) {
                char square = Cassette.at(row, column, mFrame);
                if (square == Cassette.NONE) continue;
                SquaresDrawable.drawSquare(canvas, mPaint, left + column * pitch,
                        top + row * pitch, side, true, color(square), 0);
            }
        }
    }

    private int color(char square) {
        return switch (square) {
            case Cassette.EDGE, Cassette.REEL -> mAccent;
            case Cassette.WINDOW -> mMuted;
            case Cassette.SPOKE -> mText;
            default -> mShell;
        };
    }

    private static float span(int squares) {
        return squares + (squares - 1) * GAP;
    }
}
