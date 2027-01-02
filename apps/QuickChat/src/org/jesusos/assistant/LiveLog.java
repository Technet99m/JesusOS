package org.jesusos.assistant;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.method.LinkMovementMethod;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.Base64;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/** Draws a conversation like a terminal log: the request, its steps and the plain answer. */
final class LiveLog {
    /** What a tap inside the log does. */
    interface Listener {
        void link(String address);

        void copy(String text);
    }

    private static final int SQUARES = 5;
    private static final ExecutorService READER = Executors.newSingleThreadExecutor();
    private static final LruCache<String, Bitmap> PICTURES =
            new LruCache<>(24 << 20) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };

    private final Context window;
    private final Listener listener;

    LiveLog(Context window, Listener listener) {
        this.window = window;
        this.listener = listener;
    }

    /** One square per step, or five for a longer list. */
    static String squares(List<LiveReplyState.Step> steps) {
        int all = steps.size(), done = 0;
        for (LiveReplyState.Step step : steps) if (step.done()) done++;
        if (all == 0) return "□□□";
        if (all > SQUARES) {
            done = done * SQUARES / all;
            all = SQUARES;
        }
        return "■".repeat(done) + "□".repeat(all - done);
    }

    static String progress(Context app, List<LiveReplyState.Step> steps) {
        int done = 0;
        for (LiveReplyState.Step step : steps) if (step.done()) done++;
        return steps.isEmpty()
                ? app.getString(R.string.live_working)
                : app.getString(R.string.live_progress, done, steps.size());
    }

    /** {@code > request} */
    View question(String text) {
        LinearLayout row = new LinearLayout(window);
        TextView mark = text(R.style.LiveText_Request);
        mark.setText(R.string.live_mark);
        mark.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.addView(mark, new LinearLayout.LayoutParams(dp(22), -2));
        TextView asked = text(R.style.LiveText_Request);
        asked.setText(text);
        asked.setTextIsSelectable(true);
        row.addView(asked, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    /** {@code [■] step} */
    void steps(LinearLayout into, List<LiveReplyState.Step> steps) {
        into.removeAllViews();
        for (LiveReplyState.Step step : steps) {
            TextView row = text(R.style.LiveText);
            boolean failed = step.state.equals("failed");
            String box = step.done() ? "[■]" : failed ? "[×]" : "[ ]";
            SpannableString line = new SpannableString(box + " " + step.text);
            line.setSpan(
                    new ForegroundColorSpan(
                            window.getColor(failed ? R.color.jos_error : R.color.jos_accent)),
                    0,
                    box.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            row.setText(line);
            row.setContentDescription(
                    window.getString(
                            step.done()
                                    ? R.string.live_step_done
                                    : failed ? R.string.live_step_failed : R.string.live_step_open,
                            step.text));
            into.addView(row);
        }
    }

    /** One answer, whose views stay in place while it grows. */
    final class Answer {
        final LinearLayout view = column();
        private final List<LiveBlocks.Block> shown = new ArrayList<>();
        private final LiveChat chat;
        private final boolean links;

        Answer(LiveChat chat, boolean links) {
            this.chat = chat;
            this.links = links;
        }

        void set(String markdown) {
            List<LiveBlocks.Block> next = LiveBlocks.of(markdown);
            for (int i = 0; i < next.size(); i++) {
                LiveBlocks.Block now = next.get(i), old = i < shown.size() ? shown.get(i) : null;
                if (old != null && old.same(now)) continue;
                if (old != null
                        && old.kind == LiveBlocks.Kind.TEXT
                        && now.kind == LiveBlocks.Kind.TEXT) {
                    ((TextView) view.getChildAt(i)).setText(styled(now.text, links));
                    continue;
                }
                if (old != null) view.removeViewAt(i);
                LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
                if (i > 0) place.topMargin = dp(12);
                view.addView(block(now), i, place);
            }
            while (view.getChildCount() > next.size()) view.removeViewAt(next.size());
            shown.clear();
            shown.addAll(next);
        }

        private View block(LiveBlocks.Block block) {
            switch (block.kind) {
                case CODE:
                    return code(block);
                case TABLE:
                    return table(block.rows);
                case PICTURE:
                    return picture(chat, block);
                default:
                    TextView text = text(R.style.LiveText);
                    text.setText(styled(block.text, links));
                    if (links) {
                        text.setTextIsSelectable(true);
                        text.setMovementMethod(LinkMovementMethod.getInstance());
                    }
                    return text;
            }
        }
    }

    /** The only framed block. Its name sits in the border, like the copy button. */
    private View code(LiveBlocks.Block block) {
        FrameLayout out = new FrameLayout(window);
        HorizontalScrollView scroll = new HorizontalScrollView(window);
        scroll.setBackgroundResource(R.drawable.live_code);
        scroll.setHorizontalScrollBarEnabled(false);
        TextView code = text(R.style.LiveText_Code);
        code.setText(block.text);
        code.setTextIsSelectable(true);
        code.setPadding(dp(14), dp(16), dp(14), dp(12));
        scroll.addView(code);
        FrameLayout.LayoutParams below = new FrameLayout.LayoutParams(-1, -2);
        below.topMargin = dp(20);
        out.addView(scroll, below);
        if (!block.title.isEmpty()) {
            TextView title = text(R.style.LiveText_Strong);
            title.setText(block.title);
            title.setSingleLine();
            title.setEllipsize(android.text.TextUtils.TruncateAt.END);
            title.setBackgroundColor(window.getColor(R.color.jos_surface));
            title.setPadding(dp(5), 0, dp(5), 0);
            title.setGravity(Gravity.CENTER_VERTICAL);
            FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(-2, dp(40));
            top.leftMargin = dp(12);
            top.rightMargin = dp(64);
            out.addView(title, top);
        }
        ImageButton copy = new ImageButton(window, null, 0, R.style.JosIconButton);
        copy.setImageResource(R.drawable.live_ic_copy);
        copy.setContentDescription(window.getString(R.string.live_copy_code));
        copy.setBackgroundResource(R.drawable.live_copy_back);
        copy.setOnClickListener(v -> listener.copy(block.text));
        FrameLayout.LayoutParams end = new FrameLayout.LayoutParams(dp(48), dp(40), Gravity.END);
        end.setMarginEnd(dp(4));
        out.addView(copy, end);
        return out;
    }

    private View table(List<List<String>> rows) {
        TableLayout table = new TableLayout(window);
        table.setDividerDrawable(window.getDrawable(R.drawable.live_rule));
        table.setShowDividers(LinearLayout.SHOW_DIVIDER_MIDDLE);
        int columns = 0;
        for (List<String> row : rows) columns = Math.max(columns, row.size());
        for (int r = 0; r < rows.size(); r++) {
            TableRow line = new TableRow(window);
            for (int c = 0; c < columns; c++) {
                TextView cell = text(r == 0 ? R.style.LiveText_Strong : R.style.LiveText);
                cell.setText(c < rows.get(r).size() ? styled(rows.get(r).get(c), false) : "");
                cell.setMaxWidth(dp(240));
                cell.setPaddingRelative(0, dp(8), dp(18), dp(8));
                line.addView(cell);
            }
            table.addView(line);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(window);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setHorizontalFadingEdgeEnabled(true);
        scroll.addView(table);
        return scroll;
    }

    /**
     * A picture the agent made on this phone. Nothing is ever loaded from the network, so any other
     * one stays a link.
     */
    private View picture(LiveChat chat, LiveBlocks.Block block) {
        String name = block.title.isEmpty() ? block.text : block.title;
        boolean web = block.text.startsWith("https://") || block.text.startsWith("http://");
        if (web || !chat.state.local || !chat.state.named()) {
            TextView link = text(R.style.LiveText);
            link.setText(
                    styled("[" + name.replace("]", "") + "](" + block.text + ")", web));
            if (web) link.setMovementMethod(LinkMovementMethod.getInstance());
            return link;
        }
        ImageView view = new ImageView(window);
        view.setAdjustViewBounds(true);
        view.setMaxHeight(dp(420));
        view.setScaleType(ImageView.ScaleType.FIT_START);
        view.setContentDescription(name);
        String path = block.text.startsWith("file://") ? block.text.substring(7) : block.text;
        String key = chat.state.threadId + "\n" + path;
        Bitmap known = PICTURES.get(key);
        if (known != null) {
            view.setImageBitmap(known);
            return view;
        }
        view.setMinimumHeight(dp(96));
        view.setBackgroundResource(R.drawable.live_picture);
        view.setImageResource(R.drawable.jos_ic_image);
        view.setScaleType(ImageView.ScaleType.CENTER);
        load(
                window.getApplicationContext(),
                chat.state.threadId,
                path,
                picture -> {
                    if (picture == null) return;
                    PICTURES.put(key, picture);
                    view.setBackground(null);
                    view.setMinimumHeight(0);
                    view.setScaleType(ImageView.ScaleType.FIT_START);
                    view.setImageBitmap(picture);
                });
        return view;
    }

    private static void load(Context app, String thread, String path, Consumer<Bitmap> ready) {
        Handler main = new Handler(Looper.getMainLooper());
        READER.execute(
                () -> {
                    Bitmap picture = null;
                    try {
                        byte[] data =
                                Base64.decode(
                                        T3Runtime.picture(app, thread, path), Base64.DEFAULT);
                        BitmapFactory.Options size = new BitmapFactory.Options();
                        size.inJustDecodeBounds = true;
                        BitmapFactory.decodeByteArray(data, 0, data.length, size);
                        size.inJustDecodeBounds = false;
                        size.inSampleSize = 1;
                        while (Math.max(size.outWidth, size.outHeight) / size.inSampleSize > 1600)
                            size.inSampleSize *= 2;
                        picture = BitmapFactory.decodeByteArray(data, 0, data.length, size);
                    } catch (Exception | OutOfMemoryError unavailable) {
                        // Its frame and name stay.
                    }
                    Bitmap done = picture;
                    main.post(() -> ready.accept(done));
                });
    }

    /** What the agent wants to do, without the buttons. {@code whole} is false if it's cut off. */
    View ask(
            LiveAsk ask,
            boolean whole,
            LiveAsk.Picks picks,
            Runnable changed,
            Consumer<String> write) {
        LinearLayout out = column();
        if (!ask.question()) {
            TextView title = text(R.style.LiveText_Title);
            title.setText(ask.title.isEmpty() ? window.getString(title(ask.kind)) : ask.title);
            out.addView(title);
            boolean notesFirst = ask.notesFirst(whole);
            if (notesFirst) for (String note : ask.notes) note(out, note);
            if (!ask.text.isEmpty()) {
                TextView text = text(R.style.LiveText_Quote);
                text.setText(ask.kind.equals("message") ? "“" + ask.text + "”" : ask.text);
                text.setBackgroundResource(R.drawable.live_quote);
                text.setPadding(dp(16), dp(2), 0, dp(2));
                LinearLayout.LayoutParams quote = new LinearLayout.LayoutParams(-1, -2);
                quote.topMargin = dp(8);
                out.addView(text, quote);
            }
            if (!notesFirst) for (String note : ask.notes) note(out, note);
            if (ask.cut) note(out, window.getString(R.string.live_ask_cut));
            return out;
        }
        for (LiveAsk.Question q : ask.questions) {
            TextView title = text(R.style.LiveText_Title);
            title.setText(q.text);
            if (out.getChildCount() > 0) title.setPadding(0, dp(12), 0, 0);
            out.addView(title);
            String other = picks.other(q);
            for (LiveAsk.Choice choice : q.choices)
                choice(
                        out,
                        picks.on(q, choice.value),
                        choice.label,
                        choice.note,
                        () -> {
                            picks.toggle(q, choice.value);
                            changed.run();
                        });
            if (q.custom)
                choice(
                        out,
                        !other.isEmpty(),
                        other.isEmpty() ? window.getString(R.string.live_ask_own) : other,
                        "",
                        () -> write.accept(q.id));
        }
        return out;
    }

    private void choice(LinearLayout out, boolean on, String label, String note, Runnable tap) {
        TextView row = text(R.style.LiveText);
        String box = on ? "[■] " : "[ ] ";
        SpannableString said =
                new SpannableString(box + label + (note.isEmpty() ? "" : "\n    " + note));
        said.setSpan(
                new ForegroundColorSpan(window.getColor(R.color.jos_accent)),
                0,
                3,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!note.isEmpty())
            said.setSpan(
                    new ForegroundColorSpan(window.getColor(R.color.jos_text_muted)),
                    box.length() + label.length(),
                    said.length(),
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        row.setText(said);
        row.setMinHeight(dp(48));
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setContentDescription(note.isEmpty() ? label : label + ". " + note);
        row.setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            View host, android.view.accessibility.AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        info.setClassName("android.widget.CheckBox");
                        info.setCheckable(true);
                        info.setChecked(on);
                    }
                });
        row.setFilterTouchesWhenObscured(true);
        row.setOnClickListener(v -> tap.run());
        out.addView(row);
    }

    private void note(LinearLayout out, String said) {
        TextView note = text(R.style.LiveText_Note);
        note.setText(said);
        note.setPadding(0, dp(6), 0, 0);
        out.addView(note);
    }

    private static int title(String kind) {
        switch (kind) {
            case "command":
                return R.string.live_ask_command;
            case "file-change":
            case "file_change":
            case "file":
                return R.string.live_ask_file;
            case "message":
                return R.string.live_ask_message;
            case "calendar":
                return R.string.live_ask_calendar;
            case "settings":
                return R.string.live_ask_settings;
            case "call":
                return R.string.live_ask_call;
            case "buy":
                return R.string.live_ask_buy;
            case "delete":
                return R.string.live_ask_delete;
            case "final":
                return R.string.live_ask_final;
            case "app":
                return R.string.live_ask_app;
            case "access":
                return R.string.live_ask_access;
            case "account":
                return R.string.live_ask_account;
            case "pair":
                return R.string.live_ask_pair;
            case "unclear":
                return R.string.live_ask_unclear;
            default:
                return R.string.live_ask_other;
        }
    }

    /** Old and new text, as {@code git diff} shows them. */
    View diff(String before, String after) {
        LinearLayout out = column();
        LinearLayout group = null;
        char sign = 0;
        for (LiveDiff.Line line : LiveDiff.of(before, after)) {
            if (group == null || line.sign != sign) {
                sign = line.sign;
                group = column();
                group.setPadding(dp(8), dp(6), dp(8), dp(6));
                if (sign != ' ')
                    group.setBackgroundResource(
                            sign == '+' ? R.drawable.live_added : R.drawable.live_removed);
                LinearLayout.LayoutParams place = new LinearLayout.LayoutParams(-1, -2);
                if (out.getChildCount() > 0) place.topMargin = dp(6);
                out.addView(group, place);
            }
            LinearLayout row = new LinearLayout(window);
            TextView mark = text(R.style.LiveText_Strong);
            mark.setText(String.valueOf(line.sign));
            row.addView(mark, new LinearLayout.LayoutParams(dp(18), -2));
            TextView text = text(line.sign == '-' ? R.style.LiveText_Note : R.style.LiveText);
            text.setText(line.text);
            row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
            row.setContentDescription(
                    line.sign == ' '
                            ? line.text
                            : window.getString(
                                    line.sign == '+'
                                            ? R.string.live_diff_new
                                            : R.string.live_diff_old,
                                    line.text));
            group.addView(row);
        }
        return out;
    }

    CharSequence styled(String markdown, boolean links) {
        LiveReplyText parsed = LiveReplyText.of(markdown);
        SpannableString out = new SpannableString(parsed.text);
        for (LiveReplyText.Range range : parsed.ranges) {
            Object span;
            switch (range.style) {
                case BOLD:
                case HEADING:
                    span = new StyleSpan(Typeface.BOLD);
                    break;
                case ITALIC:
                    span = new StyleSpan(Typeface.ITALIC);
                    break;
                case CODE:
                    span = new TypefaceSpan("monospace");
                    out.setSpan(
                            new ForegroundColorSpan(window.getColor(R.color.jos_accent)),
                            range.start,
                            range.end,
                            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                default:
                    String to = range.target;
                    boolean web = to.startsWith("https://") || to.startsWith("http://");
                    span =
                            links && web
                                    ? new ClickableSpan() {
                                        @Override
                                        public void onClick(View view) {
                                            listener.link(to);
                                        }

                                        @Override
                                        public void updateDrawState(android.text.TextPaint paint) {
                                            paint.setColor(window.getColor(R.color.jos_accent));
                                            paint.setUnderlineText(true);
                                        }
                                    }
                                    : new ForegroundColorSpan(window.getColor(R.color.jos_accent));
            }
            out.setSpan(span, range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }

    LinearLayout column() {
        LinearLayout out = new LinearLayout(window);
        out.setOrientation(LinearLayout.VERTICAL);
        out.setLayoutParams(new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        return out;
    }

    private TextView text(int style) {
        return new TextView(window, null, 0, style);
    }

    private int dp(float value) {
        return Math.round(value * window.getResources().getDisplayMetrics().density);
    }
}
