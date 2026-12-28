package org.jesusos.assistant;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import java.util.List;

/**
 * The tab a minimized conversation leaves at the edge of the screen. A tap brings the card back. It
 * moves up and down with the finger, and a swipe into the edge leaves only the status bar mark. It
 * never shows any of the reply.
 */
final class LiveReplyTab {
    interface Listener {
        void onTabTap();

        void onTabAway();
    }

    private final Context app;
    private final Listener listener;

    /** Where the user left it, as a share of the free height, or -1. */
    private float share = -1;

    private Context window;
    private TextView tab;
    private WindowManager.LayoutParams params;

    LiveReplyTab(Context app, Listener listener) {
        this.app = app;
        this.listener = listener;
    }

    boolean shown() {
        return tab != null;
    }

    /** {@code label} is empty unless there is news. */
    void show(CharSequence label) {
        if (tab == null && !add()) return;
        if (!label.toString().contentEquals(tab.getText())) tab.setText(label);
        String action = app.getString(R.string.live_restore);
        tab.setContentDescription(label.length() == 0 ? action : label + ". " + action);
    }

    void hide() {
        if (tab == null) return;
        window.getSystemService(WindowManager.class).removeViewImmediate(tab);
        tab = null;
        window = null;
        params = null;
    }

    private boolean add() {
        Display display =
                app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        window =
                new ContextThemeWrapper(
                        app.createDisplayContext(display)
                                .createWindowContext(
                                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null),
                        R.style.JosTheme);
        tab = (TextView) LayoutInflater.from(window).inflate(R.layout.live_tab, null);
        params =
                new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                        PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.TOP | Gravity.RIGHT;
        params.setTitle("Agents tab");
        params.windowAnimations = android.R.style.Animation_Toast;
        params.setFitInsetsTypes(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        params.y = Math.round(share < 0 ? start() : share * free());
        tab.setOnClickListener(
                v -> {
                    int[] at = new int[2];
                    v.getLocationOnScreen(at);
                    Rect here = new Rect(at[0], at[1], at[0] + v.getWidth(), at[1] + v.getHeight());
                    LiveReplyShield.cover(window, here);
                    listener.onTabTap();
                });
        tab.setOnTouchListener(new Drag(ViewConfiguration.get(window).getScaledTouchSlop()));
        tab.setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            View host, AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        info.addAction(
                                new AccessibilityNodeInfo.AccessibilityAction(
                                        R.id.live_fold, app.getString(R.string.live_fold)));
                    }

                    @Override
                    public boolean performAccessibilityAction(View host, int action, Bundle args) {
                        if (action != R.id.live_fold)
                            return super.performAccessibilityAction(host, action, args);
                        listener.onTabAway();
                        return true;
                    }
                });
        // A swipe on the tab belongs to the tab, not to Android's Back gesture.
        tab.addOnLayoutChangeListener(
                (v, left, top, right, bottom, a, b, c, d) ->
                        v.setSystemGestureExclusionRects(
                                List.of(new Rect(0, 0, right - left, bottom - top))));
        try {
            window.getSystemService(WindowManager.class).addView(tab, params);
            return true;
        } catch (RuntimeException refused) {
            // "Display over other apps" was turned off. The status bar mark still works.
            tab = null;
            window = null;
            params = null;
            return false;
        }
    }

    /** High, clear of most buttons, but below an app's own title bar. */
    private float start() {
        return Math.min(
                free(),
                Math.max(.26f * free(), 72 * window.getResources().getDisplayMetrics().density));
    }

    private int free() {
        int screen =
                window.getSystemService(WindowManager.class)
                        .getMaximumWindowMetrics()
                        .getBounds()
                        .height();
        return Math.max(
                1, screen - Math.round(160 * window.getResources().getDisplayMetrics().density));
    }

    private final class Drag implements View.OnTouchListener {
        private final int slop;
        private float x, y;
        private int from;
        private boolean moving;

        Drag(int slop) {
            this.slop = slop;
        }

        @Override
        public boolean onTouch(View view, MotionEvent event) {
            float dx = event.getRawX() - x, dy = event.getRawY() - y;
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    x = event.getRawX();
                    y = event.getRawY();
                    from = params.y;
                    moving = false;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (!moving && Math.hypot(dx, dy) > slop) {
                        moving = true;
                        view.setPressed(false);
                        view.cancelLongPress();
                    }
                    if (!moving) return false;
                    view.setTranslationX(Math.max(0, dx));
                    params.y = Math.max(0, Math.min(free(), from + Math.round(dy)));
                    window.getSystemService(WindowManager.class).updateViewLayout(view, params);
                    return true;
                case MotionEvent.ACTION_UP:
                    if (!moving) return false;
                    share = params.y / (float) free();
                    if (dx > view.getWidth() / 2f) listener.onTabAway();
                    else view.animate().translationX(0).setDuration(120);
                    return true;
                default:
                    if (moving) view.animate().translationX(0).setDuration(120);
                    return moving;
            }
        }
    }
}
