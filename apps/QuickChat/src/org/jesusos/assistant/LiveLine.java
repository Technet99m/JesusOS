package org.jesusos.assistant;

import android.content.Context;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * The line that minimized chats leave at the bottom of the screen. One chat has all of it, two or
 * three share it, and more become one summary. A tap opens, and a swipe up shows all chats. Only the
 * user's own request and the progress are on it, never any of the reply.
 */
final class LiveLine {
    interface Listener {
        void onLineTap();

        void onLineUp();

        /** Takes back what an answer has just replaced in an app. */
        void onUndo();
    }

    static final int HEIGHT = 42, GAP = 8;
    private static final int SHARED = 3;

    private final Context app;
    private final Listener listener;
    private Context window;
    private LinearLayout line;
    private WindowManager.LayoutParams params;
    private LivePlace place;
    private boolean keyboard, undo, pending;

    LiveLine(Context app, Listener listener) {
        this.app = app;
        this.listener = listener;
    }

    boolean shown() {
        return line != null;
    }

    int top() {
        int[] at = new int[2];
        line.getLocationOnScreen(at);
        return at[1];
    }

    /** Whether the line covers a part of the app, which has no room for it there. */
    boolean overApp() {
        return line != null && place == LivePlace.TOP;
    }

    /** Keeps a second tap from the app once the line is gone. Nothing if the line isn't over it. */
    Runnable shield() {
        if (!overApp()) return () -> {};
        Context host = window;
        int[] at = new int[2];
        line.getLocationOnScreen(at);
        Rect was = new Rect(at[0], at[1], at[0] + line.getWidth(), at[1] + line.getHeight());
        return () -> LiveReplyShield.cover(host, was);
    }

    /** What needs the user first, then news, then what runs. Otherwise the newest first. */
    static List<LiveChat> sorted(List<LiveChat> chats) {
        List<LiveChat> out = new ArrayList<>();
        for (int rank = 0; rank < 4; rank++)
            for (int i = chats.size() - 1; i >= 0; i--)
                if (rank(chats.get(i).state) == rank) out.add(chats.get(i));
        return out;
    }

    private static int rank(LiveReplyState state) {
        if (state.phase == LiveReplyState.Phase.WAITING) return 0;
        if (!state.live() && !state.seen) return 1;
        return state.live() ? 2 : 3;
    }

    /** "4 chats, 1 needs your OK" */
    static String summary(Context app, List<LiveChat> chats) {
        int waiting = 0;
        for (LiveChat each : chats) if (rank(each.state) == 0) waiting++;
        return waiting == 0
                ? app.getString(R.string.live_chats, chats.size())
                : app.getResources()
                        .getQuantityString(
                                R.plurals.live_chats_waiting, waiting, chats.size(), waiting);
    }

    /** "needs your OK", "done", or the squares. */
    static String status(Context app, LiveReplyState state, boolean shorter) {
        if (state.phase == LiveReplyState.Phase.WAITING)
            return app.getString(shorter ? R.string.live_ok_short : R.string.live_needs_ok);
        if (state.stopping()) return app.getString(R.string.live_line_stopping);
        if (state.live()) return LiveLog.squares(state.steps());
        switch (state.phase) {
            case STOPPED:
                return app.getString(R.string.live_line_stopped);
            case FAILED:
                return app.getString(R.string.live_line_failed);
            default:
                return app.getString(R.string.live_line_done);
        }
    }

    /** The same for a screen reader, which can't read squares. */
    static String spoken(Context app, LiveReplyState state) {
        return state.live()
                        && state.phase != LiveReplyState.Phase.WAITING
                        && !state.stopping()
                ? LiveLog.progress(app, state.steps())
                : status(app, state, false);
    }

    /** With {@code pending}, Undo was tapped and the line waits where it is for the edit. */
    void show(List<LiveChat> chats, LiveChat replaced, boolean pending) {
        if (line == null && !add()) return;
        undo = replaced != null;
        this.pending = pending;
        place();
        List<LiveChat> order = sorted(chats);
        List<String[]> parts = new ArrayList<>();
        if (replaced != null)
            parts.add(
                    new String[] {
                        app.getString(R.string.live_replaced), app.getString(R.string.live_undo), ""
                    });
        else if (order.size() > SHARED) parts.add(new String[] {summary(app, chats), "", ""});
        else
            // In the order they were asked, so that none jumps to another place.
            for (LiveChat each : chats)
                parts.add(
                        new String[] {
                            each.name(chats.size() > 1),
                            status(app, each.state, chats.size() > 1),
                            spoken(app, each.state)
                        });
        int waiting = 0;
        for (LiveChat each : chats) if (rank(each.state) == 0) waiting++;
        if (line.getChildCount() != parts.size()) {
            line.removeAllViews();
            for (int i = 0; i < parts.size(); i++) line.addView(part(i > 0));
        }
        for (int i = 0; i < parts.size(); i++) {
            LinearLayout part = (LinearLayout) line.getChildAt(i);
            boolean filled =
                    replaced == null
                            && (parts.size() == 1 ? waiting > 0 : rank(chats.get(i).state) == 0);
            part.setActivated(filled);
            TextView mark = (TextView) part.getChildAt(0);
            TextView name = (TextView) part.getChildAt(1);
            TextView state = (TextView) part.getChildAt(2);
            boolean alone = parts.size() == 1 && (order.size() <= SHARED || replaced != null);
            mark.setVisibility(alone ? View.VISIBLE : View.GONE);
            String[] said = parts.get(i);
            text(name, said[0]);
            text(state, said[1]);
            int ink = window.getColor(filled ? R.color.jos_on_accent : R.color.jos_text);
            int accent = window.getColor(filled ? R.color.jos_on_accent : R.color.jos_accent);
            name.setTextColor(ink);
            mark.setTextColor(accent);
            state.setTextColor(accent);
            part.setContentDescription(said[2].isEmpty() ? null : said[0] + ", " + said[2]);
            state.setOnClickListener(replaced == null ? null : v -> listener.onUndo());
            state.setClickable(replaced != null);
        }
    }

    private static void text(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private LinearLayout part(boolean second) {
        LinearLayout part = new LinearLayout(window);
        part.setGravity(Gravity.CENTER_VERTICAL);
        part.setBackgroundResource(R.drawable.live_line);
        part.setPadding(dp(14), 0, dp(14), 0);
        LinearLayout.LayoutParams share =
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1);
        if (second) share.setMarginStart(dp(6));
        part.setLayoutParams(share);
        TextView mark = new TextView(window, null, 0, R.style.LiveText_Strong);
        mark.setText(R.string.live_mark);
        mark.setPaddingRelative(0, 0, dp(8), 0);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        part.addView(mark);
        TextView name = new TextView(window, null, 0, R.style.LiveText);
        name.setSingleLine();
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        part.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        TextView state = new TextView(window, null, 0, R.style.LiveText_Strong);
        state.setSingleLine();
        state.setGravity(Gravity.CENTER_VERTICAL);
        state.setPaddingRelative(dp(8), 0, 0, 0);
        part.addView(state, new LinearLayout.LayoutParams(-2, -1));
        return part;
    }

    void hide() {
        if (line == null) return;
        window.getSystemService(WindowManager.class).removeViewImmediate(line);
        StatusProvider.line(app, 0);
        line = null;
        params = null;
        window = null;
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
        line = new Touch(window);
        line.setBaselineAligned(false);
        // Both focus flags together leave the keyboard to the app, but in front of this window. With
        // only the first one, the line would cover the keys.
        params =
                new WindowManager.LayoutParams(
                        Math.min(
                                window.getResources().getDisplayMetrics().widthPixels - dp(2 * GAP),
                                dp(480)),
                        dp(HEIGHT),
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                                | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM
                                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                        PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        params.setTitle("quick-chat line");
        params.windowAnimations = android.R.style.Animation_Toast;
        // Otherwise it would slide across the field on its way to the top.
        params.setCanPlayMoveAnimation(false);
        params.setFitInsetsTypes(
                WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        place = LivePlace.BOTTOM;
        keyboard = false;
        line.setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            View host, AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        info.setClickable(true);
                        info.addAction(
                                new AccessibilityNodeInfo.AccessibilityAction(
                                        AccessibilityNodeInfo.ACTION_CLICK,
                                        app.getString(R.string.live_restore)));
                        info.addAction(
                                new AccessibilityNodeInfo.AccessibilityAction(
                                        R.id.live_expand, app.getString(R.string.live_all_chats)));
                    }

                    @Override
                    public boolean performAccessibilityAction(View host, int action, Bundle args) {
                        if (action == AccessibilityNodeInfo.ACTION_CLICK) listener.onLineTap();
                        else if (action == R.id.live_expand) listener.onLineUp();
                        else return super.performAccessibilityAction(host, action, args);
                        return true;
                    }
                });
        line.addOnLayoutChangeListener(
                (v, left, top, right, bottom, a, b, c, d) -> keepGestures());
        try {
            window.getSystemService(WindowManager.class).addView(line, params);
            StatusProvider.line(app, HEIGHT + GAP);
            return true;
        } catch (RuntimeException refused) {
            // "Display over other apps" was turned off. The notification still works.
            line = null;
            params = null;
            window = null;
            return false;
        }
    }

    /**
     * Makes way for the keyboard. The window stays, because Android only tells a visible one when
     * the keyboard is gone. So does the room that apps leave for it.
     */
    private void place() {
        LivePlace next = place.next(keyboard, undo, pending);
        if (next == place) return;
        Runnable shield = place.uncovers(next) ? shield() : () -> {};
        place = next;
        boolean away = next == LivePlace.AWAY, top = next == LivePlace.TOP;
        // A screen reader goes by the view. Touches only pass through a window that is clear itself.
        line.setAlpha(away ? 0 : 1);
        params.alpha = away ? 0 : 1;
        if (away) params.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        else params.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        params.gravity = (top ? Gravity.TOP : Gravity.BOTTOM) | Gravity.CENTER_HORIZONTAL;
        params.y = top ? dp(GAP) : 0;
        keepGestures();
        window.getSystemService(WindowManager.class).updateViewLayout(line, params);
        shield.run();
    }

    /** A swipe up on the line is the line's where the system's own swipe up starts. */
    private void keepGestures() {
        if (line == null) return;
        line.setSystemGestureExclusionRects(
                place == LivePlace.BOTTOM
                        ? List.of(new Rect(0, 0, line.getWidth(), line.getHeight()))
                        : List.of());
    }

    private int dp(float value) {
        return Math.round(value * window.getResources().getDisplayMetrics().density);
    }

    /** Tells a tap from a swipe up. Undo keeps its own tap. */
    private final class Touch extends LinearLayout {
        private final GestureDetector gestures;
        private final LiveTouch touch;

        Touch(Context context) {
            super(context);
            touch = new LiveTouch(ViewConfiguration.get(context).getScaledTouchSlop());
            gestures =
                    new GestureDetector(
                            context,
                            new GestureDetector.SimpleOnGestureListener() {
                                @Override
                                public boolean onDown(MotionEvent event) {
                                    return true;
                                }

                                @Override
                                public boolean onSingleTapUp(MotionEvent event) {
                                    if (touch.tap()) listener.onLineTap();
                                    return true;
                                }

                                @Override
                                public boolean onFling(
                                        MotionEvent from, MotionEvent to, float x, float y) {
                                    if (y > 0 || -y < Math.abs(x) || !touch.swipe()) return false;
                                    listener.onLineUp();
                                    return true;
                                }
                            });
        }

        @Override
        public WindowInsets onApplyWindowInsets(WindowInsets insets) {
            boolean open = insets.isVisible(WindowInsets.Type.ime());
            // Later, because Android is still laying out this window.
            post(
                    () -> {
                        if (line != this) return;
                        keyboard = open;
                        place();
                    });
            return super.onApplyWindowInsets(insets);
        }

        /** The one place that sees every event once, whoever handles it. */
        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN)
                touch.down(event.getX(), event.getY(), onButton(event.getX(), event.getY()));
            super.dispatchTouchEvent(event);
            // Last, because a tap can take this view off the screen.
            gestures.onTouchEvent(event);
            return true;
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent event) {
            return event.getActionMasked() == MotionEvent.ACTION_MOVE
                    && touch.takes(event.getX(), event.getY());
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            return true;
        }

        private boolean onButton(float x, float y) {
            for (int i = 0; i < getChildCount(); i++) {
                LinearLayout part = (LinearLayout) getChildAt(i);
                View button = part.getChildAt(2);
                float inX = x - part.getLeft() - button.getLeft();
                float inY = y - part.getTop() - button.getTop();
                if (button.isClickable()
                        && inX >= 0
                        && inY >= 0
                        && inX < button.getWidth()
                        && inY < button.getHeight()) return true;
            }
            return false;
        }
    }
}
