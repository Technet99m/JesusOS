package org.jesusos.assistant;

import android.content.Context;
import android.graphics.Insets;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.text.format.DateUtils;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Two lists of chats: the running ones on a card, after a tap on the line, and all of them over the
 * full screen, after a swipe up. Opening one is up to {@link LiveReply}.
 */
final class LiveChats implements LiveReplyPanel.Listener {
    interface Listener {
        /** Exactly one is given: a chat of the line, or one that only T3 knows about. */
        void onOpen(LiveChat known, QuickChat other);

        void onNew();

        void onListGone();
    }

    private static final ExecutorService READER = Executors.newSingleThreadExecutor();

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());

    private Context window;
    private LiveReplyPanel panel;
    private boolean all, loading;

    /** What T3 has, or null before it answered and when it can't. */
    private List<QuickChat> history;

    private List<LiveChat> chats = List.of();
    private String search = "", drawn = "";

    /** Lets a late answer find out that its list was closed. */
    private int asked;

    LiveChats(Context app, Listener listener) {
        this.app = app;
        this.listener = listener;
    }

    boolean shown() {
        return panel != null;
    }

    void running(List<LiveChat> now) {
        open(now, false);
    }

    void all(List<LiveChat> now) {
        history = null;
        search = "";
        loading = true;
        int mine = ++asked;
        open(now, true);
        READER.execute(
                () -> {
                    List<QuickChat> found = QuickHistory.request(app, null);
                    main.post(
                            () -> {
                                if (mine != asked) return;
                                loading = false;
                                history = found;
                                if (panel != null) draw();
                            });
                });
    }

    private void open(List<LiveChat> now, boolean every) {
        remove();
        all = every;
        chats = List.copyOf(now);
        if (add()) draw();
        else hide();
    }

    void refresh(List<LiveChat> now) {
        if (panel == null) return;
        chats = List.copyOf(now);
        if (!all && chats.isEmpty()) hide();
        else draw();
    }

    /** After a rotation or another theme. */
    void rebuild(List<LiveChat> now) {
        if (panel != null) open(now, all);
    }

    void hide() {
        remove();
        asked++;
        history = null;
        loading = false;
        search = "";
    }

    private void remove() {
        drawn = "";
        if (panel == null) return;
        LiveReplyPanel old = panel;
        panel = null;
        old.listen(null);
        window.getSystemService(WindowManager.class).removeViewImmediate((View) old.getParent());
        window = null;
    }

    private void gone() {
        hide();
        listener.onListGone();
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
        WindowManager windows = window.getSystemService(WindowManager.class);
        Rect screen = windows.getMaximumWindowMetrics().getBounds();
        Host host = new Host(window);
        panel =
                (LiveReplyPanel)
                        LayoutInflater.from(window).inflate(R.layout.live_chats, host, false);
        host.addView(panel);
        panel.listen(this);
        int fill = WindowManager.LayoutParams.MATCH_PARENT;
        WindowManager.LayoutParams params =
                new WindowManager.LayoutParams(
                        all ? fill : Math.min(screen.width() - dp(16), dp(480)),
                        all ? fill : WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
                                | (all
                                        ? 0
                                        : WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                                | WindowManager.LayoutParams
                                                        .FLAG_WATCH_OUTSIDE_TOUCH),
                        PixelFormat.TRANSLUCENT);
        // Old questions are private. The disposable phone is viewed through a mirrored display.
        if (all && !ProviderLoginSession.testEmulator())
            params.flags |= WindowManager.LayoutParams.FLAG_SECURE;
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        params.y = all ? 0 : dp(8);
        params.setTitle("quick-chat list");
        params.windowAnimations = android.R.style.Animation_InputMethod;
        params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING;
        params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        params.setFitInsetsTypes(
                all ? 0 : WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
        panel.limit(all ? Integer.MAX_VALUE : Math.round(screen.height() * .6f), true, all);
        panel.setBackgroundResource(all ? R.drawable.live_page : R.drawable.live_card);
        panel.setAccessibilityPaneTitle(
                app.getString(all ? R.string.live_all_chats : R.string.quick_chats));
        visible(R.id.live_handle, !all);
        visible(R.id.live_header, all);
        visible(R.id.live_actions, !all);
        visible(R.id.live_compose, all);
        tap(R.id.live_size, this::gone);
        tap(R.id.live_chats_new, this::fresh);
        tap(R.id.live_chats_add, this::fresh);
        tap(R.id.live_chats_all, () -> all(chats));
        EditText field = panel.findViewById(R.id.live_text);
        field.setText(search);
        field.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

                    @Override
                    public void onTextChanged(CharSequence s, int a, int b, int c) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        search = text.toString();
                        if (panel != null) draw();
                    }
                });
        try {
            windows.addView(host, params);
            return true;
        } catch (RuntimeException refused) {
            // "Display over other apps" was turned off.
            panel = null;
            window = null;
            return false;
        }
    }

    private void fresh() {
        hide();
        listener.onNew();
    }

    private void tap(int id, Runnable action) {
        panel.findViewById(id).setOnClickListener(v -> action.run());
    }

    private void visible(int id, boolean on) {
        panel.findViewById(id).setVisibility(on ? View.VISIBLE : View.GONE);
    }

    // Rows

    /** One row: either end of it, and what it opens. */
    private static final class Row {
        String name = "", end = "", spoken = "";
        boolean filled, section, strong;
        LiveChat known;
        QuickChat other;
    }

    private void draw() {
        List<Row> rows = rows();
        StringBuilder key = new StringBuilder();
        for (Row row : rows) key.append(row.name).append('\t').append(row.end).append('\n');
        if (key.toString().equals(drawn)) return;
        drawn = key.toString();
        LinearLayout body = panel.findViewById(R.id.live_body);
        body.removeAllViews();
        for (Row row : rows) body.addView(row.section ? section(row) : view(row));
    }

    private List<Row> rows() {
        List<Row> out = new ArrayList<>();
        String find = search.strip().toLowerCase(Locale.ROOT);
        List<LiveChat> now = LiveLine.sorted(chats);
        for (LiveChat chat : now) {
            Row row = new Row();
            row.known = chat;
            row.name = chat.name(false);
            row.end = LiveLine.status(app, chat.state, false);
            row.spoken = LiveLine.spoken(app, chat.state);
            row.filled = chat.state.phase == LiveReplyState.Phase.WAITING;
            row.strong = true;
            if (!all || matches(row.name, find)) out.add(row);
        }
        if (!all) return out;
        List<Row> today = new ArrayList<>(), yesterday = new ArrayList<>();
        List<Row> earlier = new ArrayList<>();
        LocalDate day = LocalDate.now();
        for (QuickChat chat :
                QuickChat.filter(
                        history == null ? List.of() : history,
                        find,
                        false,
                        System.currentTimeMillis())) {
            boolean listed = false;
            for (LiveChat each : chats)
                listed |= each.state.sameConversation(chat.environmentId, chat.threadId, true);
            if (listed) continue;
            Row row = new Row();
            row.other = chat;
            row.name = chat.title.isBlank() ? app.getString(R.string.quick_untitled) : chat.title;
            LocalDate at =
                    Instant.ofEpochMilli(chat.updatedAt).atZone(ZoneId.systemDefault()).toLocalDate();
            boolean old = at.isBefore(day.minusDays(1));
            row.end =
                    old
                            ? DateUtils.formatDateTime(
                                    app,
                                    chat.updatedAt,
                                    DateUtils.FORMAT_SHOW_DATE | DateUtils.FORMAT_ABBREV_MONTH)
                            : DateFormat.getTimeFormat(app).format(chat.updatedAt);
            if (chat.state.equals("waiting") || chat.state.equals("working")) {
                row.filled = chat.state.equals("waiting");
                row.strong = true;
                row.end = row.filled ? app.getString(R.string.live_needs_ok) : "□□□";
                row.spoken =
                        row.filled ? row.end : app.getString(R.string.live_working);
                out.add(row);
            } else (old ? earlier : at.equals(day) ? today : yesterday).add(row);
        }
        List<Row> shown = new ArrayList<>();
        group(shown, R.string.live_now, out);
        group(shown, R.string.live_today, today);
        group(shown, R.string.live_yesterday, yesterday);
        group(shown, R.string.live_earlier, earlier);
        int said =
                loading
                        ? R.string.quick_loading
                        : history == null
                                ? R.string.live_history_failed
                                : !shown.isEmpty()
                                        ? 0
                                        : find.isEmpty()
                                                ? R.string.quick_empty
                                                : R.string.quick_no_matches;
        if (said != 0) {
            Row note = new Row();
            note.section = true;
            note.end = app.getString(said);
            shown.add(note);
        }
        return shown;
    }

    private static boolean matches(String name, String find) {
        return find.isEmpty() || name.toLowerCase(Locale.ROOT).contains(find);
    }

    private void group(List<Row> into, int title, List<Row> rows) {
        if (rows.isEmpty()) return;
        Row section = new Row();
        section.section = true;
        section.name = app.getString(title);
        into.add(section);
        into.addAll(rows);
    }

    private View section(Row row) {
        boolean title = !row.name.isEmpty();
        TextView view =
                new TextView(window, null, 0, title ? R.style.LiveText_Section : R.style.LiveText_Note);
        view.setText(title ? row.name : row.end);
        view.setAccessibilityHeading(title);
        if (!title) view.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        view.setPadding(dp(14), dp(14), dp(14), dp(6));
        return view;
    }

    private View view(Row row) {
        LinearLayout out = new LinearLayout(window);
        out.setGravity(Gravity.CENTER_VERTICAL);
        out.setBackgroundResource(R.drawable.live_row);
        out.setActivated(row.filled);
        out.setPadding(dp(12), 0, dp(12), 0);
        out.setMinimumHeight(dp(48));
        TextView name =
                new TextView(
                        window, null, 0, row.filled ? R.style.LiveText_Strong : R.style.LiveText);
        name.setText(row.name);
        name.setSingleLine();
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        out.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
        TextView end =
                new TextView(
                        window, null, 0, row.strong ? R.style.LiveText_Strong : R.style.LiveText_Note);
        end.setText(row.end);
        end.setPaddingRelative(dp(12), 0, 0, 0);
        out.addView(end);
        int ink = window.getColor(row.filled ? R.color.jos_on_accent : R.color.jos_text);
        name.setTextColor(ink);
        if (row.filled) end.setTextColor(ink);
        out.setContentDescription(
                row.name + ", " + (row.spoken.isEmpty() ? row.end : row.spoken));
        out.setOnClickListener(v -> listener.onOpen(row.known, row.other));
        LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
        out.setLayoutParams(place);
        return out;
    }

    private int dp(float value) {
        return Math.round(value * window.getResources().getDisplayMetrics().density);
    }

    // Drags

    @Override
    public void onDragUp() {
        if (!all) all(chats);
    }

    @Override
    public void onDragDown() {
        gone();
    }

    @Override
    public boolean onBack() {
        gone();
        return true;
    }

    private final class Host extends FrameLayout {
        Host(Context context) {
            super(context);
        }

        @Override
        public WindowInsets onApplyWindowInsets(WindowInsets insets) {
            if (all && panel != null) {
                Insets bars =
                        insets.getInsets(
                                WindowInsets.Type.systemBars()
                                        | WindowInsets.Type.displayCutout()
                                        | WindowInsets.Type.ime());
                panel.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            }
            return super.onApplyWindowInsets(insets);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) post(LiveChats.this::gone);
            return true;
        }
    }
}
