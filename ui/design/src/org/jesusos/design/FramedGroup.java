/*
 * SPDX-FileCopyrightText: The JesusOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.jesusos.design;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * A vertical group inside a thin border, with the title set into the border. The line is cut out
 * around the title instead of painted over, so the group works on any background.
 */
public final class FramedGroup extends LinearLayout {
    private final Paint mLine = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextView mTitle;
    private final float mRadius;

    public FramedGroup(Context context) {
        this(context, null);
    }

    public FramedGroup(Context context, AttributeSet attrs) {
        super(context, attrs);
        setOrientation(VERTICAL);
        setWillNotDraw(false);
        mRadius = getResources().getDimension(R.dimen.jos_radius);
        mLine.setStyle(Paint.Style.STROKE);
        mLine.setStrokeWidth(getResources().getDimension(R.dimen.jos_border));

        int side = getResources().getDimensionPixelSize(R.dimen.jos_frame_padding);
        mTitle = new TextView(context, null, 0, R.style.JosText_Frame);
        LayoutParams params = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addView(mTitle, 0, params);
        setPaddingRelative(side, 0, side,
                getResources().getDimensionPixelSize(R.dimen.jos_space_1));

        TypedArray a = context.obtainStyledAttributes(attrs, R.styleable.FramedGroup);
        setTitle(a.getText(R.styleable.FramedGroup_josTitle));
        setActive(a.getBoolean(R.styleable.FramedGroup_josActive, false));
        a.recycle();
    }

    public void setTitle(CharSequence title) {
        mTitle.setText(title);
        // Invisible, not gone: the top line keeps its place and the rows don't jump.
        mTitle.setVisibility(TextUtils.isEmpty(title) ? INVISIBLE : VISIBLE);
        invalidate();
    }

    /** The one group in use has a bright border. */
    public void setActive(boolean active) {
        mLine.setColor(getContext().getColor(active ? R.color.jos_accent : R.color.jos_border));
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float half = mLine.getStrokeWidth() / 2;
        float top = mTitle.getTop() + mTitle.getHeight() / 2f;
        canvas.save();
        if (mTitle.getVisibility() == VISIBLE) {
            canvas.clipOutRect(mTitle.getLeft(), mTitle.getTop(), mTitle.getRight(),
                    mTitle.getBottom());
        }
        canvas.drawRoundRect(half, top, getWidth() - half, getHeight() - half, mRadius, mRadius,
                mLine);
        canvas.restore();
    }
}
