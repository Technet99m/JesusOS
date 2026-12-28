package org.jesusos.wgmanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.UserManager;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.jesusos.wireguard.ManagerSession;
import org.jesusos.wireguard.ManagerSession.Action;
import org.jesusos.wireguard.ManagerSession.Review;
import org.jesusos.wireguard.ManagerSession.Row;
import org.jesusos.wireguard.ProfileException;
import org.jesusos.wireguard.StoreException;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Shared manager UI. Intents never supply input or approve a change. */
public class ManagerActivity extends Activity {
    // Serialize disk operations across pauses, rotations and new instances of this activity.
    static final Executor WORK = Executors.newSingleThreadExecutor();

    private interface Task {
        int run(ManagerSession session) throws StoreException, ProfileException;
    }

    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    finish();
                }
            };

    private volatile Object foreground;
    private ManagerSession session;
    private boolean busy;
    private AlertDialog deletion;
    private EditText config;
    private Button validate, save, discard;
    private TextView status, review, empty;
    private LinearLayout profiles;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        if (!unlocked()) {
            finish();
            return;
        }
        registerReceiver(
                screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
        setContentView(R.layout.manager);
        config = findViewById(R.id.config);
        status = findViewById(R.id.status);
        review = findViewById(R.id.review);
        validate = findViewById(R.id.validate);
        save = findViewById(R.id.save);
        discard = findViewById(R.id.discard);
        empty = findViewById(R.id.empty);
        profiles = findViewById(R.id.profiles);

        validate.setOnClickListener(
                v -> {
                    if (!interactive()) return;
                    validateInput(config.getText().toString());
                });
        save.setOnClickListener(
                v -> {
                    if (!interactive()) return;
                    Review approval = session.pending();
                    submit(model -> model.save(approval) ? R.string.saved : R.string.changed);
                });
        discard.setOnClickListener(
                v -> {
                    if (!interactive()) return;
                    config.setText(null);
                    submit(
                            model -> {
                                model.discard();
                                return R.string.discarded;
                            });
                });
    }

    private boolean unlocked() {
        KeyguardManager guard = getSystemService(KeyguardManager.class);
        return !guard.isDeviceLocked()
                && !guard.isKeyguardLocked()
                && getSystemService(UserManager.class).isUserUnlocked()
                && getSystemService(PowerManager.class).isInteractive();
    }

    final void validateInput(String input) {
        if (!canImport()) return;
        config.setText(null);
        submit(
                model -> {
                    model.validate(input);
                    return R.string.valid;
                });
    }

    final boolean canImport() {
        return foreground != null
                && !busy
                && session != null
                && session.pending() == null
                && !isFinishing()
                && unlocked();
    }

    void importsReady() {}

    final boolean interactive() {
        return foreground != null
                && !busy
                && session != null
                && !isFinishing()
                && hasWindowFocus()
                && unlocked();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (!unlocked() || config == null) {
            finish();
            return;
        }
        foreground = new Object();
        connect();
    }

    void connect() {
        connected();
    }

    final void connected() {
        submit(null);
    }

    ManagerSession openSession() throws StoreException {
        return new ManagerSession(new AndroidVault(getApplicationContext()));
    }

    boolean prepared(Row row, Action action) {
        return true;
    }

    void details(Row row, TextView state) {}

    final void refreshDetails() {
        if (foreground == null || busy || session == null) return;
        for (int i = 0; i < profiles.getChildCount(); i++) {
            View card = profiles.getChildAt(i);
            Row row = (Row) card.getTag();
            if (row.state == ManagerSession.State.RUNNING)
                details(row, card.findViewById(R.id.state));
        }
    }

    @Override
    protected void onPause() {
        foreground = null;
        session = null;
        busy = false;
        if (deletion != null) deletion.dismiss();
        if (config != null) {
            config.setText(null);
            review.setText(null);
            status.setText(null);
            profiles.removeAllViews();
        }
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        if (config != null) unregisterReceiver(screenOff);
        super.onDestroy();
    }

    // The main thread reads the model only between tasks. A paused activity cannot enqueue
    // more work or accept a late completion, including validation from a previous foreground.
    private void submit(Task task) {
        Object token = foreground;
        if (token == null || busy || isFinishing() || !unlocked()) return;
        busy = true;
        findViewById(R.id.import_actions).setVisibility(View.GONE);
        config.setEnabled(false);
        validate.setEnabled(false);
        save.setEnabled(false);
        discard.setEnabled(false);
        status.setText(R.string.working);
        ManagerSession previous = session;
        WORK.execute(
                () -> {
                    if (foreground != token || !unlocked()) return;
                    ManagerSession model = previous;
                    String notice;
                    try {
                        if (task == null) {
                            model = openSession();
                            notice = getString(R.string.ready);
                        } else {
                            notice = getString(task.run(model));
                        }
                    } catch (ProfileException invalid) {
                        // The importer supplies a fixed reason and line number, never the input.
                        notice = invalid.getMessage();
                    } catch (StoreException failure) {
                        notice =
                                failure.reason == StoreException.Reason.FULL
                                        ? getString(R.string.full)
                                        : getString(R.string.storage_problem);
                    } catch (RuntimeException failure) {
                        // Never display or log exception text from a provider.
                        model = null;
                        notice = getString(R.string.storage_problem);
                    }
                    ManagerSession completed = model;
                    String message = notice;
                    runOnUiThread(
                            () -> {
                                if (foreground != token || isFinishing()) return;
                                if (!unlocked()) {
                                    finish();
                                    return;
                                }
                                session = completed;
                                busy = false;
                                render(message);
                            });
                });
    }

    private void render(String message) {
        status.setText(message);
        profiles.removeAllViews();
        Review pending = session == null ? null : session.pending();
        config.setVisibility(pending == null ? View.VISIBLE : View.GONE);
        validate.setVisibility(pending == null ? View.VISIBLE : View.GONE);
        save.setVisibility(pending == null ? View.GONE : View.VISIBLE);
        review.setVisibility(pending == null ? View.GONE : View.VISIBLE);
        if (pending != null) {
            review.setText(
                    getString(R.string.summary, pending.number, pending.peers, pending.routes));
        }
        config.setEnabled(session != null && pending == null);
        validate.setEnabled(session != null && pending == null);
        save.setEnabled(pending != null);
        discard.setEnabled(session != null);
        discard.setText(pending == null ? R.string.clear : R.string.discard);
        if (session != null) {
            for (Row row : session.rows()) renderRow(row, pending == null);
        }
        if (session != null && pending == null) importsReady();
        empty.setVisibility(
                session != null && profiles.getChildCount() == 0 ? View.VISIBLE : View.GONE);
    }

    private void renderRow(Row row, boolean enabled) {
        View card = getLayoutInflater().inflate(R.layout.profile, profiles, false);
        card.setTag(row);
        TextView name = card.findViewById(R.id.name);
        name.setText(getString(R.string.profile, row.number));
        TextView state = card.findViewById(R.id.state);
        switch (row.state) {
            case RUNNING:
                state.setText(getString(R.string.running, row.run));
                details(row, state);
                break;
            case FAILED:
            case BLOCKED:
                state.setText(R.string.reserved);
                break;
            case STOPPED:
                state.setText(R.string.stopped);
                break;
            case UNREADABLE:
                state.setText(R.string.unreadable);
                break;
            case UNAVAILABLE:
                state.setText(R.string.unavailable);
                break;
        }
        bind(card, row, enabled, R.id.start, Action.START);
        bind(card, row, enabled, R.id.restart, Action.RESTART);
        bind(card, row, enabled, R.id.stop, Action.STOP);
        bind(card, row, enabled, R.id.delete, Action.DELETE);
        profiles.addView(card);
    }

    private void bind(View card, Row row, boolean enabled, int id, Action action) {
        Button button = card.findViewById(id);
        button.setVisibility(row.allows(action) ? View.VISIBLE : View.GONE);
        button.setEnabled(enabled);
        button.setContentDescription(getString(R.string.action, button.getText(), row.number));
        button.setOnClickListener(
                v -> {
                    if (!interactive() || session.pending() != null) return;
                    if (!prepared(row, action)) return;
                    if (action == Action.DELETE) {
                        confirmDeletion(row);
                    } else {
                        submit(
                                model ->
                                        model.act(row, action)
                                                ? R.string.updated
                                                : R.string.changed);
                    }
                });
    }

    private void confirmDeletion(Row row) {
        deletion =
                new AlertDialog.Builder(this)
                        .setMessage(getString(R.string.confirm_delete, row.number))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(
                                R.string.delete,
                                (dialog, which) -> {
                                    if (dialog == deletion
                                            && deletion.getWindow()
                                                    .getDecorView()
                                                    .hasWindowFocus()) {
                                        submit(
                                                model ->
                                                        model.act(row, Action.DELETE)
                                                                ? R.string.deleted
                                                                : R.string.changed);
                                    }
                                })
                        .create();
        deletion.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        deletion.show();
        deletion.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
}
