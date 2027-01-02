package org.jesusos.assistant;

import android.content.Context;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

/**
 * The window that shows one chat: the prompt, the small card, or the whole log over the full screen.
 * {@link LiveReply} decides what happens, and this only draws it and reports taps.
 */
final class LiveCard implements LiveReplyPanel.Listener, LiveLog.Listener {
    /** A button. The first kind is filled. */
    private static final class Act {
        final int label;
        final boolean main;
        final Runnable tap;

        /** What the user has to have read, or null. */
        final LiveAsk ask;

        final String how;

        Act(int label, boolean main, Runnable tap) {
            this(label, main, tap, null, "");
        }

        Act(int label, boolean main, Runnable tap, LiveAsk ask, String how) {
            this.label = label;
            this.main = main;
            this.tap = tap;
            this.ask = ask;
            this.how = how;
        }
    }

    private final LiveReply owner;
    private final Context app;

    // The window. All null while it is not on screen.
    private Context window;
    private LiveReplyPanel panel;
    private WindowManager.LayoutParams params;
    private LiveLog log;
    private boolean typing;
    private Insets bars = Insets.NONE;

    // What the body shows, so that growing text keeps its views.
    private String drawn = "";
    private LiveLog.Answer growing;
    private LinearLayout growingSteps;
    private String shownSteps = "", shownAsk = "", shownActs = "";
    private LiveChat shownChat;

    /** The request in the body, or null. */
    private LiveAsk askShown;

    private final LiveAsk.Place concealed = new LiveAsk.Place();

    /** Whether the small card hides a part of the open approval. */
    private boolean clipped;

    /** When the button was touched, and whether something lay over it. */
    private final LiveAsk.Touch touch = new LiveAsk.Touch();

    LiveCard(LiveReply owner) {
        this.owner = owner;
        app = owner.app;
    }

    boolean shown() {
        return panel != null;
    }

    boolean typing() {
        return typing;
    }

    boolean focused() {
        return panel != null && panel.hasWindowFocus();
    }

    /** Tells one window from the next. */
    Object window() {
        return panel;
    }

    int top() {
        int[] at = new int[2];
        panel.getLocationOnScreen(at);
        return at[1];
    }

    int screen() {
        return app.getSystemService(WindowManager.class)
                .getMaximumWindowMetrics()
                .getBounds()
                .height();
    }

    void onFrame(Runnable drawn) {
        panel.getViewTreeObserver().registerFrameCommitCallback(drawn);
    }

    void confirmCapture() {
        CameraAskActivity.confirmCapture(panel.findViewById(R.id.camera_ask_captured));
    }

    void tooLong() {
        field().setError(app.getString(R.string.send_to_agent_message_long));
    }

    /** A short screen only has room to say so without the keyboard. */
    void sayAboveKeyboard() {
        if (cramped()) hideKeyboard();
    }

    void hideKeyboard() {
        if (typing && panel != null)
            panel.getWindowInsetsController().hide(WindowInsets.Type.ime());
    }

    void sent() {
        if (panel == null) return;
        field().setText("");
        // In the full view the window keeps the focus, and with it the keyboard.
        if (owner.steps.full()) hideKeyboard();
    }

    /** Returns what covers the place where the card is now. */
    Runnable shield() {
        if (panel == null || owner.sheet != null || owner.steps.full()) return () -> {};
        Context host = window;
        View card = (View) panel.getParent();
        int[] at = new int[2];
        card.getLocationOnScreen(at);
        Rect was = new Rect(at[0], at[1], at[0] + card.getWidth(), at[1] + card.getHeight());
        return () -> LiveReplyShield.cover(host, was);
    }

    void show() {
        if (panel == null && !add()) return;
        draw();
    }

    private boolean add() {
        Display display =
                app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        window =
                owner.sheet != null
                        ? owner.sheet
                        : new ContextThemeWrapper(
                                app.createDisplayContext(display)
                                        .createWindowContext(
                                                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                                                null),
                                R.style.JosTheme);
        log = new LiveLog(window, this);
        FrameHost host = new FrameHost(window);
        panel =
                (LiveReplyPanel)
                        LayoutInflater.from(window).inflate(R.layout.live_reply, host, false);
        host.addView(panel);
        panel.listen(this);
        params =
                new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        flags(),
                        PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        // The system's keyboard guard looks for this title. See ui/ask/README.md.
        params.setTitle("Agents reply");
        params.windowAnimations = android.R.style.Animation_InputMethod;
        params.softInputMode =
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                        | (owner.steps.writing() && !shallow()
                                ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                                : 0);
        wire();
        place();
        if (owner.sheet != null) {
            // On a short screen the keyboard takes the place of what the dialog has to say. So it
            // opens with a tap on the field, as over an app.
            if (shallow())
                owner.sheet
                        .getWindow()
                        .setSoftInputMode(
                                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                                        | WindowManager.LayoutParams
                                                .SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            owner.sheet.setContentView(host);
            AssistActivity.placePanel(owner.sheet);
            return true;
        }
        try {
            window.getSystemService(WindowManager.class).addView(host, params);
            return true;
        } catch (RuntimeException refused) {
            // The user turned "display over other apps" off. The notification still works.
            panel = null;
            window = null;
            params = null;
            return false;
        }
    }

    void remove() {
        // A discard confirmation belongs only to the visible card that asked for it.
        owner.closing = false;
        if (panel == null) return;
        LiveReplyPanel old = panel;
        View host = (View) old.getParent();
        ((ImageView) old.findViewById(R.id.live_picture)).setImageBitmap(null);
        panel = null;
        drawn = shownSteps = shownAsk = shownActs = "";
        askShown = null;
        concealed.back(null, null);
        clipped = false;
        growing = null;
        growingSteps = null;
        shownChat = null;
        typing = false;
        old.listen(null);
        // The end of a touch never arrives in a window that is gone.
        untouch(touch.last());
        if (owner.sheet == null)
            window.getSystemService(WindowManager.class).removeViewImmediate(host);
        window = null;
        params = null;
        log = null;
    }

    private int flags() {
        // The whole log is a screen of its own.
        if (owner.steps.full()) return WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        int flags =
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        // Both flags together leave the keyboard to the app, but above this window. With only the
        // first one, the card would cover the keys the user is typing on.
        if (owner.steps.writing()) return flags;
        // A touch on the app ends the user's hold on the card. The app still gets that touch.
        return owner.steps.held()
                ? flags | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                : flags
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
    }

    private int dp(float value) {
        return Math.round(value * window.getResources().getDisplayMetrics().density);
    }

    /** Above the navigation area, and above the keyboard, whoever opened it. */
    private void place() {
        boolean full = owner.steps.full();
        Rect screen =
                window.getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
        params.width =
                full
                        ? WindowManager.LayoutParams.MATCH_PARENT
                        : Math.min(screen.width() - dp(16), dp(480));
        params.height =
                full
                        ? WindowManager.LayoutParams.MATCH_PARENT
                        : WindowManager.LayoutParams.WRAP_CONTENT;
        params.setFitInsetsTypes(
                full
                        ? 0
                        : WindowInsets.Type.systemBars()
                                | WindowInsets.Type.displayCutout()
                                | WindowInsets.Type.ime());
        params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.y = full ? 0 : dp(8);
        float share =
                LiveRoom.share(
                        screen.width() > screen.height(),
                        owner.ask() != null,
                        tight(),
                        typing && !owner.steps.writing(),
                        owner.chat.note != 0
                                || owner.closing
                                || owner.copyInstead(owner.chat) != null);
        panel.limit(full ? Integer.MAX_VALUE : Math.round(screen.height() * share), scrolls(), full);
        panel.setBackgroundResource(full ? R.drawable.live_page : R.drawable.live_card);
        pad();
    }

    /** The full view draws under the bars and keeps clear of them itself. */
    private void pad() {
        if (owner.steps.full() && owner.sheet == null)
            panel.setPadding(bars.left, bars.top, bars.right, bars.bottom);
        else panel.setPadding(0, 0, 0, 0);
    }

    private boolean scrolls() {
        return owner.steps.full() || owner.ask() != null;
    }

    /** Whether the screen is too short for the whole prompt above a keyboard, as in landscape. */
    private boolean shallow() {
        return LiveRoom.shallow(height());
    }

    private float height() {
        return screen() / window.getResources().getDisplayMetrics().density;
    }

    /** Then the answer and its buttons are all that fit while the user types in the app. */
    private boolean tight() {
        return panel != null
                && LiveRoom.tight(height(), typing, owner.steps.writing(), owner.steps.full());
    }

    /** Then the field is all that fits while the user types. */
    private boolean cramped() {
        return panel != null && typing && owner.steps.writing() && shallow();
    }

    /** Lets the card slide inside its own window, which is never larger than the card. */
    private final class FrameHost extends android.widget.FrameLayout {
        /** The touch that is going on, or null. */
        private LiveAsk.Touch.Down down;

        FrameHost(Context context) {
            super(context);
        }

        @Override
        public WindowInsets onApplyWindowInsets(WindowInsets insets) {
            boolean open = insets.isVisible(WindowInsets.Type.ime());
            bars =
                    insets.getInsets(
                            WindowInsets.Type.systemBars()
                                    | WindowInsets.Type.displayCutout()
                                    | WindowInsets.Type.ime());
            if (panel != null) pad();
            if (open != typing) {
                typing = open;
                post(owner::render);
            }
            return super.onApplyWindowInsets(insets);
        }

        /** The small card only hears of touches beside itself. */
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                owner.closing = false;
                owner.steps.leave();
                if (panel != null) LiveCard.this.draw();
            }
            return true;
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                // Normally the last touch has ended by now.
                if (down != null) untouch(down);
                down = touch.begin(event.getDownTime());
            }
            // Something may cover the card at any time until the finger goes up.
            if (down != null)
                down.cover(
                        (event.getFlags()
                                        & (MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                                | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED))
                                != 0);
            boolean used = super.dispatchTouchEvent(event);
            if (down != null
                    && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
                untouch(down);
                down = null;
            }
            return used;
        }

        /** The keyboard only opens for a focused window, once it is connected to the field. */
        @Override
        public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (focused) post(LiveCard.this::keyboard);
        }
    }

    /** A button posts its click when the finger goes up. So this is posted too, after it. */
    private void untouch(LiveAsk.Touch.Down down) {
        app.getMainExecutor().execute(() -> touch.end(down));
    }

    /** Once for every prompt. After that it is the user who opens and closes the keyboard. */
    private void keyboard() {
        if (panel == null || !owner.steps.writing() || !owner.opening) return;
        owner.opening = false;
        EditText field = field();
        field.requestFocus();
        // First show what goes along and where to. A tap on the field opens the keyboard.
        if (shallow()) return;
        app.getSystemService(InputMethodManager.class).showSoftInput(field, 0);
    }

    private EditText field() {
        return panel.findViewById(R.id.live_text);
    }

    // Taps and drags

    @Override
    public void onDragUp() {
        owner.dragUp();
    }

    @Override
    public void onDragDown() {
        owner.dragDown();
    }

    @Override
    public boolean onBack() {
        return owner.back();
    }

    @Override
    public void link(String address) {
        owner.link(address);
    }

    @Override
    public void copy(String text) {
        owner.copy(text);
    }

    private void wire() {
        on(R.id.live_minimize, v -> owner.moved(owner::minimize));
        on(R.id.live_header_minimize, v -> owner.moved(owner::minimize));
        on(R.id.live_header_close, v -> owner.close());
        on(R.id.live_size, v -> owner.moved(owner::dragDown));
        on(R.id.live_request_row, v -> owner.dragUp());
        on(R.id.live_more, v -> owner.dragUp());
        on(R.id.live_send, v -> owner.send());
        on(R.id.live_chat, v -> owner.openChat());
        on(R.id.live_halt, v -> owner.stop());
        on(R.id.live_mic, v -> owner.listen(!owner.listening));
        on(
                R.id.live_picture_remove,
                v -> {
                    LiveReplySource.Subject<?> subject = owner.chat.subject;
                    if (subject != null && subject.rewrite) {
                        subject.rewrite = false;
                        // Nothing else goes along with text from a menu.
                        if (subject.picture == null) subject.declined = true;
                    } else owner.chat.dropPicture();
                    draw();
                });
        on(
                R.id.live_rewrite,
                v -> {
                    LiveReplySource.Subject<?> subject = owner.chat.subject;
                    if (subject == null || subject.from.excerpt == null) return;
                    owner.chat.dropPicture();
                    subject.rewrite = true;
                    draw();
                });
        on(
                R.id.live_machine,
                v -> {
                    if (owner.chat.state != null || owner.chat.peer == null) return;
                    owner.chat.remote = !owner.chat.remote;
                    owner.chat.note = 0;
                    draw();
                });
        for (int chip : new int[] {R.id.live_shorter, R.id.live_politer, R.id.live_typos})
            on(
                    chip,
                    v -> {
                        field().setText(((TextView) v).getText());
                        owner.send();
                    });
        EditText field = field();
        // Long requests wrap, and Enter still sends.
        field.setHorizontallyScrolling(false);
        field.setMaxLines(5);
        field.setText(owner.chat.written);
        field.setSelection(field.length());
        field.setOnFocusChangeListener(
                (v, focused) -> {
                    if (focused && owner.steps.full() && !owner.steps.writing()) owner.write();
                });
        field.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        // The keyboard can still commit its last word after the question was sent.
                        if (!owner.steps.writing() || panel == null || field() != field) return;
                        owner.chat.written = text.toString();
                        sendable();
                    }
                });
        field.setOnEditorActionListener(
                (v, action, event) -> {
                    boolean enter =
                            event != null
                                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                                    && event.getAction() == KeyEvent.ACTION_DOWN
                                    && !event.isShiftPressed();
                    if (action != EditorInfo.IME_ACTION_SEND && !enter) return false;
                    owner.send();
                    return true;
                });
        // The short card doesn't scroll. A drag there opens or folds it.
        panel.findViewById(R.id.live_scroll).setOnTouchListener((v, event) -> !scrolls());
        panel.findViewById(R.id.live_scroll)
                .addOnLayoutChangeListener(
                        (v, l, t, r, b, wasL, wasT, wasR, wasB) -> {
                            if (clips() != clipped) v.post(this::clip);
                        });
        actions();
    }

    private void actions() {
        panel.setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            View host, AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        if (owner.chat.state == null) return;
                        if (owner.steps.full()) add(info, R.id.live_collapse, R.string.live_collapse);
                        else add(info, R.id.live_expand, R.string.live_expand);
                        add(info, R.id.live_fold, R.string.live_minimize);
                    }

                    private void add(AccessibilityNodeInfo info, int id, int label) {
                        info.addAction(
                                new AccessibilityNodeInfo.AccessibilityAction(
                                        id, app.getString(label)));
                    }

                    @Override
                    public boolean performAccessibilityAction(View host, int action, Bundle args) {
                        if (action == R.id.live_expand) owner.dragUp();
                        else if (action == R.id.live_collapse) owner.dragDown();
                        else if (action == R.id.live_fold) owner.minimize();
                        else return super.performAccessibilityAction(host, action, args);
                        return true;
                    }
                });
    }

    private void on(int id, View.OnClickListener listener) {
        panel.findViewById(id)
                .setOnClickListener(
                        v -> {
                            if (owner.quiet()) return;
                            if (id != R.id.live_header_close) owner.closing = false;
                            listener.onClick(v);
                        });
    }

    private void visible(int id, boolean on) {
        panel.findViewById(id).setVisibility(on ? View.VISIBLE : View.GONE);
    }

    private void text(int id, CharSequence value) {
        TextView view = panel.findViewById(id);
        if (!value.toString().contentEquals(view.getText())) view.setText(value);
    }

    // Contents

    private void draw() {
        LiveChat chat = owner.chat;
        LiveReplyState state = chat.state;
        boolean compose = owner.steps.writing(), full = owner.steps.full();
        LiveAsk ask = owner.ask();
        if (shownChat != chat) {
            shownChat = chat;
            drawn = shownSteps = shownAsk = shownActs = "";
            EditText field = field();
            if (!field.getText().toString().equals(chat.written)) field.setText(chat.written);
        }
        params.flags = flags();
        place();
        // Phone Use looks for this view before it starts a task. Nothing else may have it, and
        // the dialog over a screen that hides overlays doesn't count.
        boolean phone = owner.sheet == null && state != null && state.mayUsePhone();
        ((View) panel.getParent()).setId(phone ? R.id.live_local_run : View.NO_ID);
        if (owner.sheet == null)
            window.getSystemService(WindowManager.class)
                    .updateViewLayout((View) panel.getParent(), params);
        panel.setAccessibilityPaneTitle(
                app.getString(
                        compose && state == null ? R.string.live_pane_ask : R.string.live_pane));
        visible(R.id.live_handle, !full && state != null && !tight());
        visible(R.id.live_header, full);
        visible(R.id.live_request_row, !full && state != null && !cramped() && !tight());
        if (state != null) {
            text(R.id.live_request, state.question().replaceAll("\\s+", " ").strip());
            text(R.id.live_header_machine, machine());
            visible(R.id.live_header_close, !state.live());
        }
        List<Act> acts = acts(chat, state, ask);
        body(chat, state, ask, acts, full, compose);
        status(chat, state, ask, acts, compose);

        // The comparison of old and new text is where the user decides about it.
        boolean deciding =
                diff(chat, state, full) && (owner.canInsert(chat) || owner.canUndo(chat));
        // The whole log has the other actions elsewhere, and a code block its own Copy.
        if (full && !deciding)
            acts =
                    owner.copyInstead(chat) == null || code(chat, state)
                            ? List.of()
                            : copy(chat);
        boolean row = state != null && !compose && !acts.isEmpty();
        visible(R.id.live_actions, row);
        if (row) {
            View around = panel.findViewById(R.id.live_actions);
            around.setPaddingRelative(
                    around.getPaddingStart(),
                    tight() ? 0 : dp(8),
                    around.getPaddingEnd(),
                    dp(tight() ? 8 : 14));
            buttons(panel.findViewById(R.id.live_buttons), acts, false);
            TextView squares = panel.findViewById(R.id.live_squares);
            boolean working = state.live() && ask == null && acts.size() < 3;
            squares.setVisibility(acts.size() < 3 ? View.VISIBLE : View.GONE);
            text(R.id.live_squares, working ? LiveLog.squares(state.steps()) : "");
            squares.setContentDescription(working ? LiveLog.progress(app, state.steps()) : null);
        }
        attached(chat, compose);
        field(chat, state, ask, compose, full);
        if (!compose) return;
        if (panel.hasWindowFocus()) keyboard();
        else field().requestFocus();
    }

    /** The picture or the selected text that goes along, and where the question goes. */
    private void attached(LiveChat chat, boolean compose) {
        LiveReplySource.Subject<android.graphics.Bitmap> subject = chat.subject;
        boolean asking = compose && chat.about == null;
        boolean rewriting = asking && subject != null && subject.rewrite;
        boolean picture = asking && subject != null && subject.picture != null && !rewriting;
        boolean moved = chat.note == R.string.live_machine_changed;
        boolean fresh = asking && chat.state == null;
        visible(R.id.live_picture_row, (fresh || picture || rewriting || moved) && !cramped());
        visible(R.id.live_picture, picture);
        visible(R.id.live_picture_remove, picture || rewriting);
        boolean allowed = owner.pictureAllowed();
        ImageView shown = panel.findViewById(R.id.live_picture);
        shown.setImageBitmap(picture ? subject.picture : null);
        shown.setAlpha(allowed ? 1 : .4f);
        visible(R.id.camera_ask_captured, picture && subject.photo);
        visible(R.id.live_picture_note, (picture && !subject.photo) || rewriting || picture && !allowed);
        panel.findViewById(R.id.live_picture_remove)
                .setContentDescription(
                        app.getString(
                                rewriting
                                        ? R.string.live_text_remove
                                        : R.string.live_picture_remove));
        if (rewriting) text(R.id.live_picture_note, app.getString(R.string.live_text_attached));
        else if (picture) {
            shown.setContentDescription(app.getString(R.string.live_picture, subject.from.label));
            text(
                    R.id.live_picture_note,
                    allowed
                            ? app.getString(R.string.live_screen_attached)
                            : app.getString(
                                    R.string.live_picture_stays,
                                    chat.state == null ? chat.peer.optString("label") : machine()));
        }
        // A new conversation can choose. A follow-up stays where the conversation is.
        boolean choice = chat.state == null && chat.peer != null;
        TextView machine = panel.findViewById(R.id.live_machine);
        machine.setClickable(choice);
        machine.setCompoundDrawablesRelativeWithIntrinsicBounds(
                0, 0, choice ? R.drawable.live_ic_switch : 0, 0);
        text(R.id.live_machine, machine());
        visible(R.id.live_chips, rewriting && !cramped());
        boolean offer =
                asking
                        && !rewriting
                        && subject != null
                        && subject.from.excerpt != null
                        && !subject.declined;
        visible(R.id.live_rewrite, offer && !cramped());
        if (offer)
            text(
                    R.id.live_rewrite,
                    app.getString(
                            subject.from.selection
                                    ? R.string.live_rewrite_selection
                                    : R.string.live_rewrite_message));
    }

    /** Always there in the whole log, and otherwise only while the user writes. */
    private void field(
            LiveChat chat, LiveReplyState state, LiveAsk ask, boolean compose, boolean full) {
        visible(R.id.live_compose, compose || full);
        View row = panel.findViewById(R.id.live_compose);
        row.setBackgroundResource(full ? R.drawable.live_field : 0);
        row.setPaddingRelative(full ? dp(14) : 0, 0, full ? dp(4) : 0, 0);
        if (!compose && !full) return;
        EditText field = field();
        if (!field.getText().toString().equals(chat.written)) {
            field.setText(chat.written);
            field.setSelection(field.length());
        }
        boolean blocked = full && !compose && state != null && state.live();
        field.setEnabled(!blocked);
        field.setHint(
                chat.about != null
                        ? chat.about.changes()
                                ? ask != null && ask.editable
                                        ? R.string.live_hint_message
                                        : R.string.live_hint_why
                                : R.string.live_hint_answer
                        : ask != null || state != null && state.phase == LiveReplyState.Phase.WAITING
                                ? R.string.live_hint_waiting
                                : state == null
                                        ? R.string.live_ask_hint
                                        : state.live()
                                                ? R.string.live_hint_working
                                                : R.string.live_hint_reply);
        visible(R.id.live_chat, full && !compose && state.named());
        visible(R.id.live_halt, full && !compose && state.live() && !state.stopping());
        sendable();
    }

    private void sendable() {
        LiveChat chat = owner.chat;
        boolean compose = owner.steps.writing(), unsent = chat.unsent();
        visible(R.id.live_send, compose && unsent);
        visible(R.id.live_mic, compose && !unsent && owner.voice.available() || owner.listening);
        panel.findViewById(R.id.live_mic).setActivated(owner.listening);
        panel.findViewById(R.id.live_send)
                .setEnabled(unsent && (chat.about != null || !chat.held()));
    }

    private List<Act> copy(LiveChat chat) {
        String text = owner.copyInstead(chat);
        return List.of(new Act(copyLabel(chat), true, () -> owner.copy(text)));
    }

    /** With little room the button says that it worked, as a line of its own would hide the text. */
    private int copyLabel(LiveChat chat) {
        return tight() && chat.note == R.string.live_copied
                ? R.string.live_copied_short
                : R.string.live_copy;
    }

    /** Whether the whole log shows the answer with a code block. The comparison has none. */
    private static boolean code(LiveChat chat, LiveReplyState state) {
        return !diff(chat, state, true)
                && LiveBlocks.of(state.answer()).stream()
                        .anyMatch(block -> block.kind == LiveBlocks.Kind.CODE);
    }

    /** What the user can do now, most useful first. */
    private List<Act> acts(LiveChat chat, LiveReplyState state, LiveAsk ask) {
        List<Act> out = new ArrayList<>();
        if (state == null) return out;
        if (ask != null) {
            if (owner.answering()) return out;
            if (ask.question()) {
                out.add(new Act(R.string.live_answer, true, null, ask, "answers"));
                out.add(new Act(R.string.live_stop, false, owner::stop));
                return out;
            }
            LiveAsk.Main main = ask.main(owner.steps.full() || !clipped);
            if (main == LiveAsk.Main.ALLOW)
                out.add(new Act(allow(ask.kind), true, null, ask, "accept"));
            else if (main == LiveAsk.Main.SHOW_ALL)
                out.add(new Act(R.string.live_more, true, owner::dragUp));
            else out.add(new Act(R.string.live_open_chat, true, owner::openChat));
            // The whole log has this one too. Here the longer label needs the room.
            if (main != LiveAsk.Main.SHOW_ALL && (ask.editable || ask.canExplain))
                out.add(
                        new Act(
                                R.string.live_edit,
                                false,
                                () -> owner.explain(LiveAsk.Draft.change(ask))));
            if (ask.canRefuse) out.add(new Act(R.string.live_skip, false, null, ask, "decline"));
            return out;
        }
        int offer = offer(chat, state);
        if (offer != 0) out.add(new Act(offer, true, owner::offered));
        boolean rewrite = owner.canInsert(chat) && chat.source.excerpt != null;
        if (state.canReply() || state.live() && offer == 0)
            out.add(
                    new Act(
                            chat.unsent() ? R.string.live_draft : R.string.live_reply,
                            false,
                            owner::write));
        // Nothing can be replaced here, so the text itself comes first.
        if (offer == 0 && owner.copyInstead(chat) != null) out.addAll(0, copy(chat));
        if (rewrite) {
            String text = chat.source.insertText(state);
            out.add(new Act(copyLabel(chat), false, () -> owner.copy(text)));
        } else if (state.live()) {
            if (!state.stopping()) out.add(new Act(R.string.live_stop, false, owner::stop));
        } else out.add(new Act(R.string.live_close, false, owner::close));
        return out;
    }

    /** Whether the small card hides a part of an approval right now. */
    private boolean clips() {
        if (panel == null || owner.steps.full() || owner.steps.writing()) return false;
        LiveAsk ask = owner.ask();
        if (ask == null || ask.question()) return false;
        ScrollView scroll = panel.findViewById(R.id.live_scroll);
        return !LiveRoom.whole(scroll.getChildAt(0).getHeight(), scroll.getHeight());
    }

    /** Changes the main button with the room there is. The new one is not for a tap on its way. */
    private void clip() {
        boolean now = clips();
        if (panel == null || now == clipped) return;
        clipped = now;
        owner.chat.guard.shown(owner.ask(), true, SystemClock.uptimeMillis());
        draw();
    }

    private static int allow(String kind) {
        switch (kind) {
            case "message":
                return R.string.live_send;
            case "command":
                return R.string.live_run;
            case "calendar":
                return R.string.live_save;
            default:
                return R.string.live_allow;
        }
    }

    private int offer(LiveChat chat, LiveReplyState state) {
        switch (state.offer()) {
            case OPEN_CHAT:
                return R.string.live_open_chat;
            case CHECK_STATUS:
                return R.string.live_check_status;
            case SIGN_IN:
                return R.string.live_sign_in;
            case SEND_AGAIN:
                return R.string.live_send_again;
            case NEW_CHAT:
                return R.string.live_new_chat;
            default:
                if (owner.canUndo(chat)) return R.string.live_undo;
                if (!owner.canInsert(chat)) return 0;
                if (chat.source.excerpt != null) return R.string.live_replace;
                return chat.source.field != null && chat.source.field.equals(chat.inserted)
                        ? R.string.live_insert_again
                        : R.string.live_insert;
        }
    }

    /** Builds the row only when it changes, so that no button is replaced under a finger. */
    private void buttons(LinearLayout row, List<Act> acts, boolean wide) {
        StringBuilder key = new StringBuilder().append(wide);
        for (Act act : acts)
            key.append(' ').append(act.label).append(act.ask == null ? "" : act.ask.seen);
        if (key.toString().equals(row.getTag())) {
            for (int i = 0; i < acts.size(); i++) press(row.getChildAt(i), acts.get(i));
            return;
        }
        row.setTag(key.toString());
        row.removeAllViews();
        boolean even = wide || acts.size() > 2;
        // The wide row is below the text and has the whole width already. The other one shares its
        // line with the squares.
        if (!wide) {
            LinearLayout.LayoutParams share = (LinearLayout.LayoutParams) row.getLayoutParams();
            share.weight = even ? 1 : 0;
            share.width = even ? 0 : ViewGroup.LayoutParams.WRAP_CONTENT;
            row.setLayoutParams(share);
        }
        for (int i = 0; i < acts.size(); i++) {
            Act act = acts.get(i);
            TextView button =
                    new android.widget.Button(
                            window,
                            null,
                            0,
                            act.main ? R.style.JosButton_Primary : R.style.JosButton_Secondary);
            button.setText(act.label);
            button.setMaxLines(1);
            button.setFilterTouchesWhenObscured(true);
            button.setPadding(dp(16), 0, dp(16), 0);
            LinearLayout.LayoutParams place =
                    new LinearLayout.LayoutParams(even ? 0 : -2, dp(48), even ? 1 : 0);
            if (i > 0) place.setMarginStart(dp(8));
            press(button, act);
            row.addView(button, place);
            if (act.label == R.string.live_copied_short) {
                // Set once it is on screen, so that a screen reader says it.
                button.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                button.post(() -> button.setStateDescription(app.getString(R.string.live_copied)));
            }
        }
    }

    private void press(View button, Act act) {
        button.setOnClickListener(
                v -> {
                    if (owner.quiet()) return;
                    if (act.label != R.string.live_close) owner.closing = false;
                    // The room may have changed since the button was drawn.
                    if ("accept".equals(act.how) && clips()) clip();
                    else if (act.ask != null) owner.answer(act.ask, act.how, touch);
                    else if (act.label == R.string.live_reply
                            || act.label == R.string.live_draft
                            || act.label == R.string.live_more)
                        owner.moved(act.tap);
                    else act.tap.run();
                });
    }

    private String machine() {
        LiveChat chat = owner.chat;
        if (!chat.away()) return app.getString(R.string.live_on_phone);
        if (chat.state != null)
            return chat.state.machine.isEmpty()
                    ? app.getString(R.string.live_other_machine)
                    : chat.state.machine;
        String name = chat.peer.optString("label"), project = chat.peer.optString("project");
        return project.isEmpty() || project.equals(name) ? name : name + " · " + project;
    }

    private void status(
            LiveChat chat, LiveReplyState state, LiveAsk ask, List<Act> acts, boolean compose) {
        int line = 0;
        if (compose) {
            if (owner.listening) line = R.string.live_listening;
            else if (chat.about != null && !chat.about.fits(ask)) line = R.string.live_answer_stale;
            else if (owner.sheet != null
                    && chat.note == 0
                    && !chat.held()
                    && (chat.subject == null || chat.subject.picture == null))
                line = R.string.live_text_only;
        } else if (state.stopping()) {
            line = R.string.live_stopping;
        } else if (state.reconnecting) {
            line = R.string.live_reconnecting;
        } else if (state.phase == LiveReplyState.Phase.SENDING) {
            line = R.string.live_sending;
        } else if (ask != null && owner.answering()) {
            line = R.string.live_sending;
        } else if (ask != null && "stale".equals(state.answer)) {
            line = R.string.live_answer_stale;
        } else if (ask != null && "failed".equals(state.answer)) {
            line = R.string.live_answer_failed;
        } else if (state.phase == LiveReplyState.Phase.WORKING
                && state.answer().isEmpty()
                && state.steps().isEmpty()) {
            line = R.string.live_working;
        }
        String said = line == 0 ? "" : app.getString(line);
        boolean onButton = acts.stream().anyMatch(a -> a.label == R.string.live_copied_short);
        if (line == 0 && chat.note != 0 && !onButton)
            said = app.getString(chat.note, chat.source.label);
        // Without room for both, the answer and Copy say enough.
        else if (line == 0
                && !compose
                && !tight()
                && owner.copyInstead(chat) != null)
            said = app.getString(R.string.live_copy_instead);
        // Close asked first, because there is unsent text.
        if (owner.closing && !compose) said = app.getString(R.string.live_discard);
        if (compose && said.isEmpty() && chat.held() && chat.about == null)
            said =
                    state.phase == LiveReplyState.Phase.WAITING || state.observationLost()
                            ? problem(state)
                            : app.getString(
                                    state.stopUnclear()
                                            ? R.string.live_stop_unclear
                                            : R.string.live_held);
        visible(R.id.live_status, !said.isEmpty() && !cramped());
        text(R.id.live_status, said);
    }

    /** What to say in place of an answer, or "". */
    private String problem(LiveReplyState state) {
        int said = problemText(state);
        return said == 0 ? "" : app.getString(said, machine());
    }

    private int problemText(LiveReplyState state) {
        switch (state.phase) {
            case WAITING:
                if (owner.ask() != null) return 0;
                // The chat on the phone may not be paired with that machine. The user can still
                // answer there.
                if ("approval".equals(state.kind))
                    return !owner.chat.away()
                            ? R.string.live_approval
                            : state.capped
                                    ? R.string.live_approval_capped
                                    : R.string.live_approval_away;
                return owner.chat.away() ? R.string.live_waiting_away : R.string.live_waiting;
            case STOPPED:
                return R.string.live_stopped;
            case DONE:
                return state.answer().isEmpty() ? R.string.live_no_text : 0;
            case FAILED:
                if (state.stopUnclear()) return R.string.live_stop_unclear;
                if ("signed_out".equals(state.reason)) return R.string.live_signed_out;
                if ("limit".equals(state.reason)) return R.string.live_limit;
                if (state.editable() && "model_unavailable".equals(state.reason))
                    return R.string.models_refused;
                if (state.editable()) return R.string.live_refused;
                if (!state.answer().isEmpty()) return R.string.live_broken;
                if (state.reason.isEmpty()) return R.string.live_failed_long;
                if (state.offer() != LiveReplyState.Offer.SEND_AGAIN)
                    return R.string.live_check_before_asking;
                return "offline".equals(state.reason)
                        ? R.string.live_offline
                        : R.string.live_not_confirmed;
            default:
                return 0;
        }
    }

    /** Whether the log shows old and new text instead of the answer. */
    private static boolean diff(LiveChat chat, LiveReplyState state, boolean full) {
        return full
                && state != null
                && state.phase == LiveReplyState.Phase.DONE
                && chat.source.excerpt != null
                && chat.source.rewritten(state) != null;
    }

    private void body(
            LiveChat chat,
            LiveReplyState state,
            LiveAsk ask,
            List<Act> acts,
            boolean full,
            boolean compose) {
        LinearLayout body = panel.findViewById(R.id.live_body);
        ScrollView scroll = panel.findViewById(R.id.live_scroll);
        boolean empty = state == null || cramped();
        boolean diff = diff(chat, state, full);
        String key =
                empty
                        ? "empty"
                        : full
                                + " "
                                + compose
                                + " "
                                + diff
                                + " "
                                + state.turns.size()
                                + " "
                                + state.messageId
                                + " "
                                + state.turnId
                                + " "
                                + state.turns.get(0).question.hashCode()
                                + " "
                                + state.question().hashCode()
                                + " "
                                // The short card shows a finished answer from its start.
                                + (full || state.live())
                                + " "
                                + problem(state);
        boolean fresh = !key.equals(drawn), atEnd = !scroll.canScrollVertically(1);
        boolean arrived = LiveAsk.arrived(askShown, ask);
        int place = -1;
        if (fresh) {
            // Only another view of the chat starts over. Its end must not move the text away from
            // someone who reads it.
            boolean same = drawn.startsWith(full + " ") && !empty;
            boolean reading = !atEnd || ask != null && !arrived;
            if (full && same && reading) place = scroll.getScrollY();
            else if (empty && drawn.startsWith("true "))
                concealed.hide(chat, askShown, scroll.getScrollY());
            else if (!empty) {
                int before = concealed.back(chat, ask);
                if (full) place = before;
            }
            drawn = key;
            growing = null;
            growingSteps = null;
            shownSteps = shownAsk = "";
            body.removeAllViews();
            if (!empty) build(body, chat, state, full, diff);
            int kept = place;
            if (kept >= 0) scroll.post(() -> scroll.scrollTo(0, kept));
        }
        scroll.setVerticalScrollBarEnabled(full);
        scroll.setVisibility(empty ? View.GONE : View.VISIBLE);
        visible(R.id.live_more, false);
        if (empty) return;
        if (!diff) {
            boolean small = !full && (ask != null || !state.answer().isEmpty() && !state.live());
            String steps = small ? "" : key(state.steps());
            if (!steps.equals(shownSteps)) {
                shownSteps = steps;
                log.steps(growingSteps, small ? List.of() : state.steps());
                growingSteps.setVisibility(steps.isEmpty() ? View.GONE : View.VISIBLE);
            }
            // The small card has no room for both, and the request comes first.
            String answer = !full && ask != null ? "" : state.answer();
            growing.set(shorter(answer, full, compose || tight() && !state.live()));
            growing.view.setVisibility(answer.isEmpty() ? View.GONE : View.VISIBLE);
            asked(body.findViewById(R.id.live_ask), chat, ask, acts, full, compose);
        }
        // A request is read from its start. After that the user scrolls. Picking an answer or
        // drawing the same request again moves nothing.
        boolean start = LiveAsk.toStart(askShown, ask, fresh, atEnd, place);
        askShown = ask;
        if (full && ask != null) {
            if (start) scroll.post(() -> start(scroll, body));
        } else if (full && (fresh || atEnd) && (state.live() || fresh))
            follow(scroll, state, body, fresh);
        else if (!full && state.live() && ask == null) follow(scroll, state, body, false);
        // The card may still be at the end of the steps it followed.
        else if (!full && (fresh || arrived)) scroll.post(() -> scroll.scrollTo(0, 0));
        if (!full && !compose && ask == null && !state.live()) panel.post(this::more);
    }

    private static String key(List<LiveReplyState.Step> steps) {
        StringBuilder out = new StringBuilder();
        for (LiveReplyState.Step step : steps) out.append(step.state).append(step.text).append('\n');
        return out.toString();
    }

    /** Above the message field or a keyboard there is only room for the first lines. */
    private static String shorter(String answer, boolean full, boolean little) {
        if (full || !little) return answer;
        String flat = LiveReplyText.of(answer).text.replaceAll("\\s+", " ");
        return flat.length() <= 90 ? flat : flat.substring(0, 90) + "…";
    }

    private void build(
            LinearLayout body, LiveChat chat, LiveReplyState state, boolean full, boolean diff) {
        for (int i = 0; i < state.turns.size(); i++) {
            LiveReplyState.Turn turn = state.turns.get(i);
            boolean last = i == state.turns.size() - 1;
            if (!full && !last) continue;
            if (full && !turn.question.isEmpty())
                body.addView(log.question(turn.question), gap(body, 24));
            if (last && diff) {
                body.addView(
                        log.diff(chat.source.excerpt, chat.source.rewritten(state)), gap(body, 12));
                continue;
            }
            LinearLayout steps = log.column();
            LinearLayout.LayoutParams in = gap(body, 12);
            in.setMarginStart(dp(22));
            body.addView(steps, in);
            LiveLog.Answer answer = log.new Answer(chat, full);
            LinearLayout.LayoutParams below = gap(body, 12);
            if (!full) below.setMarginStart(dp(22));
            body.addView(answer.view, below);
            if (last) {
                growingSteps = steps;
                growing = answer;
                steps.setVisibility(View.GONE);
                LinearLayout ask = log.column();
                ask.setId(R.id.live_ask);
                ask.setVisibility(View.GONE);
                body.addView(ask, in);
            } else {
                log.steps(steps, turn.steps);
                steps.setVisibility(turn.steps.isEmpty() ? View.GONE : View.VISIBLE);
                answer.set(turn.answer);
                answer.view.setVisibility(turn.answer.isEmpty() ? View.GONE : View.VISIBLE);
                if (turn.cut) body.addView(note(app.getString(R.string.live_cut)), gap(body, 6));
            }
        }
        String problem = problem(state);
        if (!problem.isEmpty()) {
            LinearLayout.LayoutParams place = gap(body, 12);
            if (!full) place.setMarginStart(dp(22));
            TextView said = note(problem);
            said.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            body.addView(said, place);
        }
    }

    private LinearLayout.LayoutParams gap(LinearLayout body, int above) {
        LinearLayout.LayoutParams out = new LinearLayout.LayoutParams(-1, -2);
        if (body.getChildCount() > 0) out.topMargin = dp(above);
        return out;
    }

    private TextView note(String said) {
        TextView view = new TextView(window, null, 0, R.style.LiveText_Note);
        view.setText(said);
        return view;
    }

    /** The request itself, and in the whole log its buttons right below. */
    private void asked(
            LinearLayout into,
            LiveChat chat,
            LiveAsk ask,
            List<Act> acts,
            boolean full,
            boolean compose) {
        into.setVisibility(ask == null ? View.GONE : View.VISIBLE);
        StringBuilder key = new StringBuilder();
        if (ask != null) {
            key.append(ask.seen).append(full).append(compose).append(owner.answering());
            key.append(!full && clipped);
            for (LiveAsk.Question q : ask.questions) {
                key.append('|').append(chat.picks.other(q));
                for (LiveAsk.Choice c : q.choices) key.append(chat.picks.on(q, c.value));
            }
        }
        boolean moved = !key.toString().equals(shownAsk);
        // Looking at a new request starts its clock. Picking an answer doesn't.
        chat.guard.shown(ask, moved && shownAsk.isEmpty(), SystemClock.uptimeMillis());
        if (!moved) return;
        shownAsk = key.toString();
        into.removeAllViews();
        if (ask == null) return;
        into.addView(
                log.ask(
                        ask,
                        full || !clipped,
                        chat.picks,
                        () -> {
                            if (panel != null) draw();
                        },
                        question -> owner.explain(LiveAsk.Draft.answer(ask, question))));
        if (!full || compose || acts.isEmpty()) return;
        LinearLayout row = new LinearLayout(window);
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
        place.topMargin = dp(12);
        into.addView(row, place);
        buttons(row, acts, true);
    }

    /** Shows the open request from its heading on. Its buttons are below it. */
    private void start(ScrollView scroll, LinearLayout body) {
        View ask = panel == null ? null : body.findViewById(R.id.live_ask);
        if (ask != null) scroll.scrollTo(0, Math.max(0, ask.getTop() - dp(8)));
    }

    /** A running answer shows its newest lines. A finished one is read from its question. */
    private void follow(ScrollView scroll, LiveReplyState state, LinearLayout body, boolean fresh) {
        scroll.post(
                () -> {
                    if (panel == null) return;
                    int to = Math.max(0, body.getHeight() - scroll.getHeight());
                    if (fresh && !state.live() && growingSteps != null) {
                        int first = body.indexOfChild(growingSteps) - 1;
                        if (first >= 0) to = Math.max(0, body.getChildAt(first).getTop() - dp(8));
                    }
                    scroll.scrollTo(0, to);
                });
    }

    /** Says that a long answer goes on below the card's edge. */
    private void more() {
        if (panel == null || owner.steps.full() || owner.steps.writing()) return;
        ScrollView scroll = panel.findViewById(R.id.live_scroll);
        visible(
                R.id.live_more,
                scroll.getChildAt(0).getHeight() > scroll.getHeight() + dp(4) && !typing);
    }
}
