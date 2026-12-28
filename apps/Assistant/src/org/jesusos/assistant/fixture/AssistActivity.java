package org.jesusos.assistant.fixture;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.jesusos.assistant.fixture.DemoThreads.Chat;
import org.jesusos.assistant.fixture.DemoThreads.Destination;
import org.jesusos.assistant.fixture.DemoThreads.State;

/** An explicit assist invocation opens the panel. Intent data never starts or fills a request. */
public final class AssistActivity extends Activity {
    private final Handler replies = new Handler(Looper.getMainLooper());
    private SharedPreferences storage;
    private DemoThreads book;
    // Null when saved linked requests are malformed. Local threads still work.
    private LinkedPanel linked;
    private EditText draft;
    private Button send;
    private LinearLayout history;
    private ScrollView scroll;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (!unlocked()) {
            return;
        }
        storage = getSharedPreferences("demo-threads-v1", MODE_PRIVATE);
        try {
            book = DemoThreads.restore(storage.getAll());
        } catch (IllegalArgumentException invalid) {
            Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        setContentView(R.layout.assist);
        if (Build.VERSION.SDK_INT >= 33) {
            setRecentsScreenshotEnabled(false);
        }
        getWindow().getDecorView().setFilterTouchesWhenObscured(true);
        WindowManager.LayoutParams panel = getWindow().getAttributes();
        panel.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        panel.width = dp(Math.min(520, getResources().getConfiguration().screenWidthDp - 24));
        panel.y = dp(12);
        getWindow().setAttributes(panel);

        draft = findViewById(R.id.draft);
        send = findViewById(R.id.send);
        history = findViewById(R.id.history);
        scroll = findViewById(R.id.scroll);
        findViewById(R.id.close).setOnClickListener(view -> finish());
        findViewById(R.id.threads).setOnClickListener(this::openMenu);
        findViewById(R.id.phone).setOnClickListener(view -> create(Destination.PHONE));
        findViewById(R.id.farm).setOnClickListener(view -> composeLinked());
        send.setOnClickListener(view -> sendOrStop());
        draft.setFilters(new InputFilter[] {new InputFilter.LengthFilter(DemoThreads.MAX_DRAFT)});
        draft.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int a, int b, int c) {}

                    @Override
                    public void onTextChanged(CharSequence s, int a, int b, int c) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        if (book.current != null
                                && draft.isEnabled()
                                && draft.getVisibility() == View.VISIBLE
                                && !book.current.draft.contentEquals(text)
                                && unlocked()) {
                            book.edit(text.toString());
                            save();
                            showStatus();
                        }
                    }
                });
        try {
            linked = new LinkedPanel(this, this::unlocked, this::render);
        } catch (IllegalArgumentException invalid) {
            Toast.makeText(this, R.string.linked_load_failed, Toast.LENGTH_LONG).show();
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private boolean unlocked() {
        if (isFinishing() || isDestroyed()) {
            return false;
        }
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        if (lock == null || lock.isKeyguardLocked() || lock.isDeviceLocked()) {
            finish();
            return false;
        }
        return true;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (unlocked()) {
            if (linked != null) {
                linked.resume();
            }
            render();
        }
    }

    @Override
    protected void onPause() {
        replies.removeCallbacksAndMessages(null);
        if (linked != null) {
            linked.pause();
        }
        if (book != null) {
            book.pause();
            save();
        }
        super.onPause();
    }

    private void save() {
        SharedPreferences.Editor edit = storage.edit().clear();
        book.snapshot().forEach(edit::putString);
        edit.apply();
    }

    private void create(Destination destination) {
        if (unlocked() && book.chats.size() < DemoThreads.MAX_CHATS) {
            book.create(destination);
            save();
            render();
        }
    }

    private void composeLinked() {
        if (!unlocked()) {
            return;
        }
        if (linked == null) {
            Toast.makeText(this, R.string.linked_load_failed, Toast.LENGTH_LONG).show();
        } else if (linked.compose()) {
            leaveLocal();
            render();
        }
    }

    private void leaveLocal() {
        book.select(null);
        save();
    }

    private void sendOrStop() {
        if (book.current == null || !unlocked()) {
            return;
        }
        if (book.current.state == State.RUNNING) {
            book.stop();
        } else {
            Object token = book.send();
            if (token != null) {
                Chat chat = book.current;
                int characters = chat.draft.codePointCount(0, chat.draft.length());
                String reply =
                        getResources()
                                .getQuantityString(
                                        R.plurals.reply,
                                        characters,
                                        chat.turns.size() + 1,
                                        characters);
                replies.postDelayed(
                        () -> {
                            if (unlocked() && book.complete(token, reply)) {
                                save();
                                render();
                            }
                        },
                        5000);
            }
        }
        save();
        render();
    }

    private String label(Chat chat) {
        int name = chat.destination == Destination.PHONE ? R.string.phone : R.string.farm;
        return getString(R.string.thread_label, getString(name), chat.id);
    }

    private void openMenu(View anchor) {
        if (!unlocked()) {
            return;
        }
        PopupMenu popup = new PopupMenu(this, anchor);
        Menu menu = popup.getMenu();
        menu.add(R.string.new_thread).setOnMenuItemClickListener(item -> select(null));
        for (Chat chat : book.chats) {
            menu.add(label(chat))
                    .setCheckable(true)
                    .setChecked(chat == book.current)
                    .setOnMenuItemClickListener(item -> select(chat));
        }
        if (linked != null) {
            linked.addThreads(menu, this::leaveLocal);
        }
        menu.add(R.string.simulate_offline)
                .setCheckable(true)
                .setChecked(book.offline)
                .setOnMenuItemClickListener(
                        item -> {
                            if (unlocked()) {
                                book.setOffline(!book.offline);
                                save();
                                render();
                            }
                            return true;
                        });
        if (book.current != null) {
            menu.add(R.string.delete).setOnMenuItemClickListener(item -> confirmDelete());
        }
        if (linked != null && linked.isOpen()) {
            linked.addSimulation(menu);
        }
        popup.show();
    }

    private boolean select(Chat chat) {
        if (unlocked()) {
            if (linked != null) {
                linked.close();
            }
            book.select(chat);
            save();
            render();
        }
        return true;
    }

    private boolean confirmDelete() {
        if (unlocked()) {
            book.pause();
            save();
            render();
            new AlertDialog.Builder(this)
                    .setMessage(getString(R.string.delete_confirm, book.current.id))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(
                            R.string.delete_action,
                            (dialog, button) -> {
                                if (unlocked()) {
                                    book.deleteCurrent();
                                    save();
                                    render();
                                }
                            })
                    .show();
        }
        return true;
    }

    private void render() {
        Chat chat = book.current;
        if (chat == null || chat.state != State.RUNNING) {
            replies.removeCallbacksAndMessages(null);
        }
        boolean showLinked = chat == null && linked != null && linked.isOpen();
        findViewById(R.id.linked).setVisibility(showLinked ? View.VISIBLE : View.GONE);
        findViewById(R.id.chooser)
                .setVisibility(chat == null && !showLinked ? View.VISIBLE : View.GONE);
        findViewById(R.id.chat).setVisibility(chat == null ? View.GONE : View.VISIBLE);
        TextView destination = findViewById(R.id.destination);
        destination.setVisibility(chat == null && !showLinked ? View.GONE : View.VISIBLE);
        history.removeAllViews();
        if (showLinked) {
            destination.setText(R.string.farm);
            draft.setText("");
            send.setVisibility(View.GONE);
            linked.render();
            return;
        }
        if (chat == null) {
            boolean full = book.chats.size() >= DemoThreads.MAX_CHATS;
            TextView title = findViewById(R.id.choose_title);
            title.setText(full ? R.string.full : R.string.choose);
            findViewById(R.id.phone).setVisibility(full ? View.GONE : View.VISIBLE);
            draft.setText("");
            send.setVisibility(View.GONE);
            return;
        }
        destination.setText(label(chat));
        for (DemoThreads.Turn turn : chat.turns) {
            addMessage(turn.prompt, true);
            addMessage(turn.reply, false);
        }
        if (!chat.draft.contentEquals(draft.getText())) {
            draft.setText(chat.draft);
            draft.setSelection(draft.length());
        }
        showStatus();
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void addMessage(String body, boolean user) {
        TextView row = new TextView(this);
        row.setText(body);
        row.setTextSize(user ? 16 : 14);
        row.setTextColor(Color.rgb(20, 40, 51));
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (user) {
            row.setBackgroundColor(Color.rgb(221, 237, 234));
        }
        history.addView(row);
    }

    private void showStatus() {
        Chat chat = book.current;
        boolean full = chat.turns.size() >= DemoThreads.MAX_TURNS;
        boolean running = chat.state == State.RUNNING;
        draft.setVisibility(full ? View.GONE : View.VISIBLE);
        draft.setEnabled(!running);
        send.setVisibility(full ? View.GONE : View.VISIBLE);
        send.setText(
                running
                        ? R.string.stop
                        : chat.state == State.READY ? R.string.send : R.string.retry);
        send.setEnabled(running || !chat.draft.trim().isEmpty());
        send.setAlpha(send.isEnabled() ? 1f : 0.5f);

        TextView status = findViewById(R.id.status);
        if (full) {
            status.setText(R.string.history_full);
        } else if (book.offline) {
            status.setText(R.string.offline);
        } else if (running) {
            status.setText(R.string.running);
        } else if (chat.state == State.STOPPED) {
            status.setText(R.string.stopped);
        } else {
            status.setText(chat.state == State.READY ? "" : getString(R.string.paused));
        }
        status.setVisibility(status.length() == 0 ? View.GONE : View.VISIBLE);
    }
}
