package org.jesusos.assistant;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.view.Gravity;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;

/**
 * Takes the second tap of a double tap on a button that made the card smaller. It would otherwise
 * press whatever the app has in that place.
 */
final class LiveReplyShield {
    private LiveReplyShield() {}

    static void cover(Context window, Rect area) {
        if (area.isEmpty()) return;
        WindowManager manager = window.getSystemService(WindowManager.class);
        View shield = new View(window);
        WindowManager.LayoutParams params =
                new WindowManager.LayoutParams(
                        area.width(),
                        area.height(),
                        area.left,
                        area.top,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                        PixelFormat.TRANSPARENT);
        params.gravity = Gravity.TOP | Gravity.LEFT;
        params.setFitInsetsTypes(0);
        params.setTitle("Agents tap guard");
        params.windowAnimations = 0;
        try {
            manager.addView(shield, params);
        } catch (RuntimeException refused) {
            return;
        }
        shield.postDelayed(
                () -> manager.removeViewImmediate(shield), ViewConfiguration.getDoubleTapTimeout());
    }
}
