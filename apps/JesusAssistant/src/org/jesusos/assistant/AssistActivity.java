package org.jesusos.assistant;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.text.Editable;
import android.text.InputFilter;
import android.text.TextWatcher;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.PopupMenu;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.util.Date;
import java.util.StringJoiner;
import org.jesusos.assistant.LocalThreads.State;

/**
 * Both launcher and assist intents open the panel. Neither can supply a command or an approval.
 * Text confirmed in ShareActivity arrives in this process and only becomes a new draft.
 */
public final class AssistActivity extends Activity {
    private static final long APPROVAL_MS = 30_000;
    private SharedPreferences storage;
    private LocalThreads book;
    private boolean resumed;
    private EditText draft;
    private Button threads, send, approve, stop, time;
    private TextView status, history, quote;
    private ScrollView scroll;
    private AlertDialog deletion;
    private LinkedPanel linked;
    private final Runnable saveDraft = this::save;
    private final Runnable expire = this::stopRequest;
    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    finish();
                }
            };

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        if (!unlocked(this)) {
            SharedDraft.take(SystemClock.elapsedRealtime());
            return;
        }

        storage = getSharedPreferences("threads", MODE_PRIVATE);
        try {
            book = LocalThreads.restore(storage.getAll());
        } catch (IllegalArgumentException malformed) {
            SharedDraft.take(SystemClock.elapsedRealtime());
            Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        registerReceiver(
                screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
        setContentView(R.layout.panel);
        placePanel(this);

        quote = findViewById(R.id.quoted_context);
        draft = findViewById(R.id.draft);
        threads = findViewById(R.id.threads);
        send = findViewById(R.id.send);
        stop = findViewById(R.id.stop);
        approve = findViewById(R.id.approve);
        time = findViewById(R.id.time);
        status = findViewById(R.id.status);
        history = findViewById(R.id.history);
        scroll = findViewById(R.id.scroll);
        linked = new LinkedPanel(this, book, this::interactive);
        if (LinkedOutbox.available(this)) {
            View images = findViewById(R.id.visual_open);
            images.setVisibility(View.VISIBLE);
            images.setOnClickListener(
                    view -> {
                        if (interactive()
                                && hasWindowFocus()
                                && !linked.confirming()
                                && book.state() != State.CONFIRM) {
                            startActivity(new Intent(this, AskActivity.class));
                        }
                    });
        }
        findViewById(R.id.close).setOnClickListener(view -> finish());
        findViewById(R.id.new_thread).setOnClickListener(view -> createThread());
        threads.setOnClickListener(view -> chooseThread());
        send.setOnClickListener(view -> submit());
        stop.setOnClickListener(view -> stopRequest());
        time.setOnClickListener(
                view -> {
                    if (interactive() && book.context() == null && book.draft().isEmpty()) {
                        book.edit(getString(R.string.time));
                        update();
                    }
                });
        draft.setFilters(new InputFilter[] {new InputFilter.LengthFilter(LocalThreads.MAX_DRAFT)});
        draft.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence text, int a, int b, int c) {}

                    @Override
                    public void onTextChanged(CharSequence text, int a, int b, int c) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        if (!interactive() || book.draft().contentEquals(text)) return;
                        book.edit(text.toString());
                        draft.removeCallbacks(saveDraft);
                        draft.postDelayed(saveDraft, 200);
                        linked.clearError();
                        controls();
                    }
                });
    }

    static void placePanel(Activity activity) {
        WindowManager.LayoutParams panel = activity.getWindow().getAttributes();
        float density = activity.getResources().getDisplayMetrics().density;
        int screenWidth = activity.getResources().getConfiguration().screenWidthDp;
        panel.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        panel.width = Math.round(density * Math.min(520, screenWidth - 24));
        panel.y = Math.round(12 * density);
        activity.getWindow().setAttributes(panel);
    }

    /** Finishes the activity if the device or user is locked. */
    static boolean unlocked(Activity activity) {
        if (activity.isFinishing() || activity.isDestroyed()) return false;
        KeyguardManager lock = activity.getSystemService(KeyguardManager.class);
        if (lock.isDeviceLocked()
                || lock.isKeyguardLocked()
                || !activity.getSystemService(PowerManager.class).isInteractive()
                || !activity.getSystemService(UserManager.class).isUserUnlocked()) {
            activity.finish();
            return false;
        }
        return true;
    }

    private boolean interactive() {
        return resumed && unlocked(this);
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Check expiry when the panel can actually accept the confirmed text.
        SharedDraft incoming = SharedDraft.take(SystemClock.elapsedRealtime());
        resumed = unlocked(this);
        if (!resumed) return;
        if (incoming != null) {
            if (book.createDraft(incoming)) save();
            else Toast.makeText(this, R.string.no_space, Toast.LENGTH_LONG).show();
        }
        render();
        AgentPanel.refresh(this);
        if (AgentMode.available(this) && !AgentMode.decided(this)) AgentMode.launch(this);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // System UI can cover a resumed activity without calling onPause.
        if (!hasFocus && resumed && book != null && book.state() == State.CONFIRM) {
            book.stop();
            update();
        }
        if (!hasFocus && linked != null) linked.cancel();
    }

    @Override
    protected void onPause() {
        resumed = false;
        if (book != null) {
            if (deletion != null) deletion.dismiss();
            linked.pause();
            if (book.state() == State.CONFIRM) book.stop();
            clearApproval();
            save();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (book != null) unregisterReceiver(screenOff);
        super.onDestroy();
    }

    private void save() {
        draft.removeCallbacks(saveDraft);
        // The whole private file is one validated snapshot. Replace the old version's key
        // together with the new value so a later read never sees a mixed store.
        SharedPreferences.Editor editor = storage.edit().clear();
        book.snapshot().forEach(editor::putString);
        editor.apply();
    }

    private void update() {
        save();
        render();
    }

    private void createThread() {
        if (!interactive()) return;
        if (!book.create()) {
            Toast.makeText(this, R.string.no_space, Toast.LENGTH_SHORT).show();
            return;
        }
        update();
    }

    private void chooseThread() {
        if (!interactive()) return;
        if (book.state() == State.CONFIRM) stopRequest();
        linked.cancel();
        PopupMenu menu = new PopupMenu(this, threads);
        for (int id : book.ids()) {
            menu.getMenu()
                    .add(getString(R.string.thread, id))
                    .setCheckable(true)
                    .setChecked(id == book.currentId())
                    .setOnMenuItemClickListener(
                            item -> {
                                if (interactive()) {
                                    book.select(id);
                                    update();
                                }
                                return true;
                            });
        }
        menu.getMenu()
                .add(R.string.delete_thread)
                .setOnMenuItemClickListener(
                        item -> {
                            if (interactive()) confirmDelete(book.currentId());
                            return true;
                        });
        menu.show();
    }

    private void confirmDelete(int id) {
        deletion =
                new AlertDialog.Builder(this)
                        .setMessage(getString(R.string.delete_message, id))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(
                                R.string.delete,
                                (dialog, button) -> {
                                    if (interactive() && id == book.currentId()) {
                                        book.deleteCurrent();
                                        update();
                                    }
                                })
                        .show();
        deletion.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }

    private void submit() {
        if (!interactive()
                || !hasWindowFocus()
                || linked.confirming()
                || book.state() == State.CONFIRM) return;
        boolean retryOffline = book.state() == State.OFFLINE;
        Object token = book.submit();
        if (token != null) {
            int id = book.currentId();
            long deadline = SystemClock.elapsedRealtime() + APPROVAL_MS;
            approve.setOnClickListener(
                    view -> {
                        if (!interactive()
                                || !hasWindowFocus()
                                || book.currentId() != id
                                || book.state() != State.CONFIRM) return;
                        if (SystemClock.elapsedRealtime() >= deadline) {
                            stopRequest();
                            return;
                        }
                        Date clock = new Date();
                        String result =
                                getString(
                                        R.string.time_result,
                                        DateFormat.getMediumDateFormat(this).format(clock),
                                        DateFormat.getTimeFormat(this).format(clock));
                        if (book.confirmTime(token, result)) update();
                    });
            approve.postDelayed(expire, APPROVAL_MS);
        }
        update();
        if (retryOffline) status.setText(R.string.retry_offline);
    }

    private void clearApproval() {
        approve.removeCallbacks(expire);
        approve.setOnClickListener(null);
    }

    private void stopRequest() {
        if (!interactive()) return;
        book.stop();
        update();
    }

    private void render() {
        threads.setText(getString(R.string.thread, book.currentId()));
        SharedDraft context = book.context();
        quote.setText(context == null ? "" : context.text);
        quote.setVisibility(context == null ? View.GONE : View.VISIBLE);
        findViewById(R.id.quote_shortened)
                .setVisibility(context != null && context.shortened ? View.VISIBLE : View.GONE);
        findViewById(R.id.quote_links)
                .setVisibility(context != null && context.linksChanged ? View.VISIBLE : View.GONE);
        draft.setHint(context == null ? R.string.draft_hint : R.string.instruction_hint);
        StringJoiner entries = new StringJoiner("\n");
        for (String value : book.times()) entries.add(getString(R.string.history_item, value));
        history.setText(entries.toString());
        history.setVisibility(entries.length() == 0 ? View.GONE : View.VISIBLE);
        if (!book.draft().contentEquals(draft.getText())) {
            draft.setText(book.draft());
            draft.setSelection(draft.length());
        }
        linked.clearError();
        linked.refresh();
        controls();
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private void controls() {
        State state = book.state();
        boolean confirming = state == State.CONFIRM;
        boolean clock = book.draft().equals(getString(R.string.time));
        if (confirming) {
            getWindow().getInsetsController().hide(WindowInsets.Type.ime());
            status.setText(getString(R.string.confirm_time, book.currentId()));
        } else {
            clearApproval();
            if (state == State.OFFLINE) status.setText(R.string.offline);
            else if (state == State.STOPPED) status.setText(R.string.stopped);
            else status.setText(clock ? R.string.time_description : R.string.draft_status);
        }
        draft.setEnabled(!confirming);
        // Keep Review on the right and Run once on the left so a second tap cannot approve.
        boolean stoppable = confirming || state == State.OFFLINE;
        // Keep the Create draft tap target empty when the preview opens this panel.
        boolean shortcut = book.context() == null && book.draft().isEmpty();
        time.setVisibility(stoppable ? View.GONE : shortcut ? View.VISIBLE : View.INVISIBLE);
        approve.setVisibility(confirming ? View.VISIBLE : View.GONE);
        stop.setVisibility(stoppable ? View.VISIBLE : View.GONE);
        send.setVisibility(confirming ? View.GONE : View.VISIBLE);
        send.setEnabled(!book.draft().trim().isEmpty());
        send.setAlpha(send.isEnabled() ? 1f : 0.5f);
        send.setText(
                state != State.DRAFT ? R.string.retry : clock ? R.string.review : R.string.save);
        linked.show();
    }
}
