package org.jesusos.assistant;

import android.content.Context;
import android.util.AttributeSet;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

/** The floating card. Turns vertical drags into up and down, and limits the card's height. */
public final class LiveReplyPanel extends LinearLayout {
    interface Listener {
        void onDragUp();

        void onDragDown();

        /** Back or Escape, while the card has the keyboard. Returns whether it was used. */
        boolean onBack();
    }

    private final int slop;
    private final float fling;
    private Listener listener;
    private int limit = Integer.MAX_VALUE;
    private boolean scrolls, fills;
    private float downX, downY;
    private boolean dragging;
    private VelocityTracker velocity;
    private OnBackInvokedDispatcher backs;
    private final OnBackInvokedCallback back =
            () -> {
                if (listener != null) listener.onBack();
            };

    public LiveReplyPanel(Context context, AttributeSet attributes) {
        super(context, attributes);
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        fling = 600 * getResources().getDisplayMetrics().density;
    }

    void listen(Listener next) {
        listener = next;
    }

    /**
     * At most this tall, in pixels. The scrolling part gives way first. Without {@code scrolling} a
     * drag there moves the card. With {@code fill} it is always that tall.
     */
    void limit(int pixels, boolean scrolling, boolean fill) {
        if (limit == pixels && scrolls == scrolling && fills == fill) return;
        fills = fill;
        limit = pixels;
        scrolls = scrolling;
        requestLayout();
    }

    @Override
    protected void onMeasure(int width, int height) {
        int max = limit;
        View scroll = findViewById(R.id.live_frame);
        LayoutParams params = (LayoutParams) scroll.getLayoutParams();
        params.weight = 0;
        params.height = LayoutParams.WRAP_CONTENT;
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        // In very large text the rest alone can be taller. It must not be cut off.
        int rest = getMeasuredHeight();
        if (scroll.getVisibility() != GONE) rest -= scroll.getMeasuredHeight();
        max = Math.max(max, rest);
        if (MeasureSpec.getMode(height) != MeasureSpec.UNSPECIFIED)
            max = Math.min(max, MeasureSpec.getSize(height));
        if (getMeasuredHeight() <= max && !fills) return;
        // Everything else keeps its height, and the text gets what is left.
        params.weight = 1;
        params.height = 0;
        super.onMeasure(width, MeasureSpec.makeMeasureSpec(max, MeasureSpec.EXACTLY));
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = event.getRawX();
                downY = event.getRawY();
                dragging = false;
                track(event, true);
                return false;
            case MotionEvent.ACTION_MOVE:
                track(event, false);
                float dy = event.getRawY() - downY;
                if (Math.abs(dy) < slop || Math.abs(dy) < Math.abs(event.getRawX() - downX))
                    return false;
                // The text scrolls by itself unless it has reached that end.
                View frame = findViewById(R.id.live_frame);
                ScrollView scroll = findViewById(R.id.live_scroll);
                boolean inside = event.getY() >= frame.getTop() && event.getY() < frame.getBottom();
                View page = ((ViewGroup) frame).getChildAt(1);
                if (inside
                        && scrolls
                        && page instanceof LiveReplyPage
                        && page.isShown()
                        && ((LiveReplyPage) page).ready()) {
                    if (dy < 0 || !((LiveReplyPage) page).atTop()) return false;
                } else if (inside && scrolls && scroll.canScrollVertically(dy > 0 ? -1 : 1))
                    return false;
                // So does a message that is longer than its field.
                View field = findViewById(R.id.live_text), row = findViewById(R.id.live_compose);
                if (row.getVisibility() == VISIBLE
                        && event.getY() >= row.getTop()
                        && (field.canScrollVertically(1) || field.canScrollVertically(-1)))
                    return false;
                dragging = true;
                return true;
            default:
                return false;
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        track(event, event.getActionMasked() == MotionEvent.ACTION_DOWN);
        float dy = event.getRawY() - downY;
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                return true;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && Math.abs(dy) > slop) dragging = true;
                if (dragging) setTranslationY(Math.max(0, dy));
                return true;
            case MotionEvent.ACTION_UP:
                velocity.computeCurrentVelocity(1000);
                float speed = velocity.getYVelocity();
                boolean far = Math.abs(dy) > 40 * getResources().getDisplayMetrics().density;
                if (dragging && listener != null) {
                    if (dy > 0 && (far || speed > fling)) {
                        listener.onDragDown();
                        // It may have closed the card, or only made it shorter.
                        if (listener == null) return true;
                    } else if (dy < 0 && (far || speed < -fling)) listener.onDragUp();
                }
                animate().translationY(0).setDuration(120);
                return true;
            case MotionEvent.ACTION_CANCEL:
                animate().translationY(0).setDuration(120);
                return true;
            default:
                return true;
        }
    }

    private void track(MotionEvent event, boolean fresh) {
        if (velocity == null) velocity = VelocityTracker.obtain();
        if (fresh) velocity.clear();
        MotionEvent raw = MotionEvent.obtain(event);
        raw.setLocation(event.getRawX(), event.getRawY());
        velocity.addMovement(raw);
        raw.recycle();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (backs != null) backs.unregisterOnBackInvokedCallback(back);
        backs = null;
        super.onDetachedFromWindow();
        if (velocity != null) velocity.recycle();
        velocity = null;
    }

    /** Android 13 and later deliver Back here and not as a key. The keyboard still closes first. */
    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        backs = findOnBackInvokedDispatcher();
        if (backs != null)
            backs.registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        boolean back =
                event.getKeyCode() == KeyEvent.KEYCODE_BACK
                        || event.getKeyCode() == KeyEvent.KEYCODE_ESCAPE;
        if (!back || listener == null) return super.dispatchKeyEvent(event);
        return event.getAction() != KeyEvent.ACTION_UP || listener.onBack();
    }
}
