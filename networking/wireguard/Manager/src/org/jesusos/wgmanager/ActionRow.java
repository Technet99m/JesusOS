package org.jesusos.wgmanager;

import android.content.Context;
import android.util.AttributeSet;
import android.widget.Button;
import android.widget.LinearLayout;

/** Keep equal-width actions on one line only when every translated label fits. */
public final class ActionRow extends LinearLayout {
    public ActionRow(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int visible = 0, widest = 0;
        for (int i = 0; i < getChildCount(); i++) {
            Button button = (Button) getChildAt(i);
            if (button.getVisibility() == GONE) continue;
            int label = (int) Math.ceil(button.getPaint().measureText(button.getText().toString()));
            int padded = label + button.getCompoundPaddingLeft() + button.getCompoundPaddingRight();
            widest = Math.max(widest, Math.max(padded, button.getMinWidth()));
            visible++;
        }
        boolean stack = widest * visible > MeasureSpec.getSize(widthSpec);
        setOrientation(stack ? VERTICAL : HORIZONTAL);
        for (int i = 0; i < getChildCount(); i++) {
            LayoutParams params = (LayoutParams) getChildAt(i).getLayoutParams();
            params.width = stack ? LayoutParams.MATCH_PARENT : 0;
            params.weight = stack ? 0 : 1;
        }
        super.onMeasure(widthSpec, heightSpec);
    }
}
