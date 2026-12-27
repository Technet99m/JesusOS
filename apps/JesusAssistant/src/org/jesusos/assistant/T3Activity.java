package org.jesusos.assistant;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.ListView;
import android.widget.TextView;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeoutException;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * T3 Code on this phone: lists, creates and resumes local threads through {@link T3Runtime}. It
 * needs no agent mode or screen access. It ignores everything in the launching intent. Titles,
 * messages and failure details stay in memory and are never logged.
 */
public final class T3Activity extends Activity {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private enum Op {
        LIST("list", R.string.t3_loading),
        NEW("new", R.string.t3_creating),
        OPEN("open", R.string.t3_opening);

        final String wire;
        final int running;

        Op(String wire, int running) {
            this.wire = wire;
            this.running = running;
        }
    }

    /** A thread, or a message with its role in place of the ID. */
    private static final class Item {
        final String key, text;

        Item(String key, String text) {
            this.key = key;
            this.text = text;
        }
    }

    /** A checked response. Messages are null if the runtime sent none. */
    private static final class Reply {
        final String project, selected;
        final List<Item> threads, messages;

        Reply(String project, List<Item> threads, String selected, List<Item> messages) {
            this.project = project;
            this.threads = threads;
            this.selected = selected;
            this.messages = messages;
        }
    }

    private Session session;
    private View root;
    private ListView threads, messages;
    private TextView project, messagesNote;
    private View threadsEmpty;
    private Rows threadRows, messageRows;
    private Dialog composer;
    private final OnBackInvokedCallback back = this::showList;
    private boolean backRegistered;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Object retained = getLastNonConfigurationInstance();
        session = retained instanceof Session ? (Session) retained : new Session(this);
        session.screen = this;

        setContentView(R.layout.t3);
        root = findViewById(R.id.t3_root);
        fitSystemBars();
        threads = findViewById(R.id.t3_threads);
        messages = findViewById(R.id.t3_messages);

        View header = getLayoutInflater().inflate(R.layout.t3_header, threads, false);
        providerButton(header);
        project = header.findViewById(R.id.t3_project);
        threadsEmpty = header.findViewById(R.id.t3_threads_empty);
        threads.addHeaderView(header, null, false);
        threadRows = new Rows(true);
        threads.setAdapter(threadRows);
        threads.setOnItemClickListener(
                (list, view, position, id) -> {
                    Object item = list.getItemAtPosition(position);
                    if (item instanceof Item) session.start(Op.OPEN, ((Item) item).key, null);
                });

        messagesNote = new TextView(this, null, 0, R.style.JosText_Note);
        messages.addHeaderView(messagesNote, null, false);
        // Sits where the message box will go.
        View footer = getLayoutInflater().inflate(R.layout.t3_signed_out, messages, false);
        providerButton(footer);
        messages.addFooterView(footer, null, false);
        messageRows = new Rows(false);
        messages.setAdapter(messageRows);

        findViewById(R.id.t3_back).setOnClickListener(view -> showList());
        findViewById(R.id.t3_new).setOnClickListener(view -> compose());
        findViewById(R.id.t3_reconnect).setOnClickListener(view -> session.reconnect());
        render();
        if (session.open != null) showLatest();
        if (session.composing) compose();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // singleTask clears the sign-in screen on launcher re-entry. onResume follows both
        // onCreate and onNewIntent, so only one replacement is needed.
        if (ProviderLoginActivity.pending()) {
            startActivity(
                    new Intent(this, ProviderLoginActivity.class)
                            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
    }

    private void providerButton(View parent) {
        parent.findViewById(R.id.t3_provider_sign_in)
                .setOnClickListener(
                        view -> startActivity(new Intent(this, ProviderLoginActivity.class)));
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (ProviderLoginActivity.pending()) return;
        // Picks up threads made elsewhere. Leaves an open thread and running work alone.
        if (!session.busy() && session.open == null && !session.composing) {
            session.start(Op.LIST, null, null);
        }
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return session;
    }

    @Override
    protected void onDestroy() {
        // The session remembers that the dialog was open and what was typed.
        if (composer != null) {
            composer.setOnDismissListener(null);
            composer.dismiss();
        }
        if (session.screen == this) session.screen = null;
        if (!isChangingConfigurations()) session.worker.shutdown();
        super.onDestroy();
    }

    private void showList() {
        session.open = null;
        session.messages = null;
        render();
        if (!session.busy()) session.start(Op.LIST, null, null);
    }

    private void compose() {
        if (session.busy() || session.project == null || composer != null) return;
        session.composing = true;
        Dialog dialog = new Dialog(this, R.style.JosTheme_Overlay);
        dialog.setContentView(R.layout.t3_new);
        dialog.getWindow()
                .setLayout(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.WRAP_CONTENT);
        dialog.getWindow()
                .setSoftInputMode(
                        WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                                | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        EditText title = dialog.findViewById(R.id.t3_new_title);
        title.setText(session.draft);
        title.setSelection(title.length());
        title.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int start, int n, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int n) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        session.draft = text.toString();
                    }
                });
        title.setOnEditorActionListener(
                (view, action, event) -> {
                    if (action != EditorInfo.IME_ACTION_DONE) return false;
                    create();
                    return true;
                });
        dialog.findViewById(R.id.t3_new_create).setOnClickListener(view -> create());
        dialog.findViewById(R.id.t3_new_cancel).setOnClickListener(view -> dialog.cancel());
        dialog.setOnDismissListener(
                closed -> {
                    composer = null;
                    session.composing = false;
                });
        composer = dialog;
        dialog.show();
        title.requestFocus();
    }

    private void create() {
        if (composer == null || session.busy()) return;
        composer.dismiss();
        String title = session.draft.strip();
        session.start(Op.NEW, null, title.isEmpty() ? getString(R.string.t3_new_default) : title);
    }

    private void render() {
        boolean thread = session.open != null;
        text(
                findViewById(R.id.t3_heading),
                thread ? label(session.title(session.open)) : getString(R.string.t3_title));
        show(findViewById(R.id.t3_back), thread);
        show(threads, !thread);
        show(messages, thread);
        text(
                project,
                session.project == null ? getString(R.string.t3_project_unknown) : session.project);
        show(threadsEmpty, session.project != null && session.threads.isEmpty());
        threadRows.set(session.threads);

        List<Item> shown = session.messages == null ? List.of() : session.messages;
        text(
                messagesNote,
                !shown.isEmpty()
                        ? ""
                        : getString(
                                session.messages == null
                                        ? R.string.t3_messages_missing
                                        : R.string.t3_messages_empty));
        messageRows.set(shown);

        TextView status = findViewById(R.id.t3_status);
        show(status, session.busy());
        if (session.busy()) text(status, getString(session.running.running));
        TextView error = findViewById(R.id.t3_error);
        show(error, session.error != 0);
        if (session.error != 0) text(error, errorText());
        show(findViewById(R.id.t3_reconnect), session.error != 0);
        View create = findViewById(R.id.t3_new);
        show(create, !thread);
        create.setEnabled(!session.busy() && session.project != null);
        show(findViewById(R.id.t3_bar), !thread || session.busy() || session.error != 0);

        if (thread == backRegistered) return;
        backRegistered = thread;
        // Only registered inside a thread, so Back from the list leaves as usual.
        if (thread) {
            getOnBackInvokedDispatcher()
                    .registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT, back);
        } else {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(back);
        }
    }

    private String errorText() {
        String text = getString(session.error);
        if (session.failed == Op.NEW) return text + " " + getString(R.string.t3_error_new);
        if (session.project != null) return text + " " + getString(R.string.t3_error_stale);
        return text;
    }

    private String label(String title) {
        return title == null || title.isBlank() ? getString(R.string.t3_untitled) : title;
    }

    private void showLatest() {
        messages.setSelection(messages.getCount() - 1);
    }

    private static void show(View view, boolean visible) {
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** Skips unchanged text, which a screen reader would announce again. */
    private static void text(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        root.setOnApplyWindowInsetsListener(
                (view, insets) -> {
                    Insets bars =
                            insets.getInsets(
                                    WindowInsets.Type.systemBars()
                                            | WindowInsets.Type.displayCutout());
                    view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                    return WindowInsets.CONSUMED;
                });
        int night = getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        int light =
                WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        getWindow()
                .getInsetsController()
                .setSystemBarsAppearance(
                        night == Configuration.UI_MODE_NIGHT_YES ? 0 : light, light);
    }

    private final class Rows extends BaseAdapter {
        private final boolean forThreads;
        private List<Item> items = List.of();

        Rows(boolean forThreads) {
            this.forThreads = forThreads;
        }

        void set(List<Item> next) {
            items = next;
            // Also refreshes which rows can be tapped.
            notifyDataSetChanged();
        }

        @Override
        public int getCount() {
            return items.size();
        }

        @Override
        public Object getItem(int position) {
            return items.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public boolean areAllItemsEnabled() {
            return false;
        }

        @Override
        public boolean isEnabled(int position) {
            return forThreads && !session.busy();
        }

        @Override
        public View getView(int position, View reused, ViewGroup parent) {
            View row =
                    reused != null
                            ? reused
                            : getLayoutInflater().inflate(R.layout.t3_row, parent, false);
            Item item = items.get(position);
            TextView label = row.findViewById(R.id.t3_row_label);
            TextView text = row.findViewById(R.id.t3_row_text);
            if (forThreads) {
                label.setText(
                        item.key.equals(session.selected)
                                ? R.string.t3_resume_last
                                : R.string.t3_resume);
                text.setText(label(item.text));
            } else {
                label.setText(role(item.key));
                text.setText(item.text);
            }
            return row;
        }

        private int role(String role) {
            switch (role) {
                case "user":
                    return R.string.t3_role_user;
                case "assistant":
                    return R.string.t3_role_agent;
                case "system":
                    return R.string.t3_role_system;
                default:
                    return R.string.t3_role_other;
            }
        }
    }

    /** State and work that survive rotation. Used only on the main thread, except the worker. */
    private static final class Session {
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        private final Context app;
        T3Activity screen;

        String project; // Null until the first answer.
        List<Item> threads = List.of();
        String selected; // The runtime's last opened thread.
        String open; // The thread on screen, or null for the list.
        List<Item> messages;

        Op running, failed;
        String failedId;
        int error;

        boolean composing;
        String draft = "";

        Session(Context context) {
            app = context.getApplicationContext();
        }

        boolean busy() {
            return running != null;
        }

        String title(String id) {
            for (Item thread : threads) if (thread.key.equals(id)) return thread.text;
            return null;
        }

        /** Never repeats a create, which may have worked before the failure. */
        void reconnect() {
            if (failed == Op.OPEN) start(Op.OPEN, failedId, null);
            else start(Op.LIST, null, null);
        }

        void start(Op op, String id, String title) {
            if (busy()) return;
            running = op;
            failed = null;
            failedId = null;
            error = 0;
            changed();
            worker.execute(
                    () -> {
                        Reply reply = null;
                        int problem = 0;
                        try {
                            reply = parse(T3Runtime.call(app, op.wire, id, title));
                        } catch (Exception | LinkageError failure) {
                            problem = explain(failure);
                        }
                        Reply result = reply;
                        int code = problem;
                        MAIN.post(() -> finish(op, id, result, code));
                    });
        }

        private void finish(Op op, String id, Reply reply, int problem) {
            running = null;
            if (reply == null) {
                error = problem;
                failed = op;
                failedId = id;
                changed();
                return;
            }
            project = reply.project;
            threads = reply.threads;
            selected = reply.selected;
            if (op == Op.NEW) draft = "";
            if (op != Op.LIST) {
                // Without a selection, a new thread simply appears in the list.
                open = op == Op.OPEN ? id : selected;
                messages = reply.messages;
                if (op == Op.NEW && messages == null) messages = List.of();
            }
            changed();
            if (open != null && screen != null) screen.showLatest();
        }

        private void changed() {
            if (screen != null) screen.render();
        }
    }

    /** Fixed text only. The exception's own message could contain private data. */
    private static int explain(Throwable failure) {
        if (failure instanceof FileNotFoundException || failure instanceof LinkageError) {
            return R.string.t3_error_missing;
        }
        if (failure instanceof SocketTimeoutException || failure instanceof TimeoutException) {
            return R.string.t3_error_timeout;
        }
        if (failure instanceof IOException) return R.string.t3_error_connect;
        if (failure instanceof SecurityException) return R.string.t3_error_blocked;
        if (failure instanceof JSONException) return R.string.t3_error_response;
        return R.string.t3_error_failed;
    }

    private static Reply parse(JSONObject json) throws JSONException {
        if (json == null) throw new JSONException("empty");
        List<Item> threads = items(json.getJSONArray("threads"), "id", "title");
        for (Item thread : threads) {
            if (thread.key.isEmpty()) throw new JSONException("id");
        }
        String selected = json.isNull("selected") ? "" : json.getString("selected");
        return new Reply(
                clean(json.getString("project")),
                threads,
                selected.isEmpty() ? null : selected,
                json.isNull("messages")
                        ? null
                        : items(json.getJSONArray("messages"), "role", "text"));
    }

    private static List<Item> items(JSONArray array, String key, String text) throws JSONException {
        List<Item> items = new ArrayList<>(array.length());
        for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.getJSONObject(i);
            items.add(new Item(item.getString(key), clean(item.getString(text))));
        }
        return items;
    }

    /** Drops characters that could disguise or reorder untrusted text. */
    private static String clean(String text) {
        StringBuilder kept = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            boolean hidden =
                    (Character.isISOControl(c) && c != '\n' && c != '\t')
                            || c == 0x200E
                            || c == 0x200F
                            || (c >= 0x202A && c <= 0x202E)
                            || (c >= 0x2066 && c <= 0x2069);
            if (!hidden) kept.append(c);
        }
        return kept.toString();
    }
}
