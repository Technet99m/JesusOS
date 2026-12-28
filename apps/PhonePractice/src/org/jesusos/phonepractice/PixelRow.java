package org.jesusos.phonepractice;

import android.content.Context;
import android.graphics.Canvas;
import android.os.Bundle;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.util.TypedValue;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;

/**
 * Draws its label without telling accessibility services what it says, like a badly built app.
 *
 * <p>Services that ask for unimportant views still see an unlabelled box, but only a touch opens
 * it.
 */
final class PixelRow extends View {
    static final int TEXT_SP = 18;

    private final TextPaint paint = new TextPaint(TextPaint.ANTI_ALIAS_FLAG);
    private CharSequence label = "";
    private StaticLayout text;
    private int position;

    PixelRow(Context context) {
        super(context);
        paint.density = getResources().getDisplayMetrics().density;
        paint.setColor(context.getColor(R.color.ink));
        paint.setTextSize(
                TypedValue.applyDimension(
                        TypedValue.COMPLEX_UNIT_SP, TEXT_SP, getResources().getDisplayMetrics()));
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    // ListView can replace its rows' accessibility delegates after recycling.
    @Override
    public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        info.setClickable(false);
        info.removeAction(AccessibilityAction.ACTION_CLICK);
        info.setCollectionItemInfo(
                new AccessibilityNodeInfo.CollectionItemInfo.Builder()
                        .setRowIndex(position)
                        .build());
    }

    @Override
    public boolean performAccessibilityAction(int action, Bundle args) {
        return action != AccessibilityNodeInfo.ACTION_CLICK
                && super.performAccessibilityAction(action, args);
    }

    void show(int row, CharSequence value) {
        position = row;
        label = value;
        text = null;
        invalidate();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        text = null;
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth() - getPaddingLeft() - getPaddingRight();
        if (width <= 0) return;
        if (text == null) {
            text =
                    StaticLayout.Builder.obtain(label, 0, label.length(), paint, width)
                            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                            .build();
        }
        canvas.save();
        canvas.translate(getPaddingLeft(), (getHeight() - text.getHeight()) / 2f);
        text.draw(canvas);
        canvas.restore();
    }
}
