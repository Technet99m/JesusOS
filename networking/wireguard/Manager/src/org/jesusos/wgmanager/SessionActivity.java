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
import android.widget.ScrollView;
import android.widget.TextView;

import org.jesusos.wireguard.ManagerSession;
import org.jesusos.wireguard.ManagerSession.Review;
import org.jesusos.wireguard.ProfileException;
import org.jesusos.wireguard.StoreException;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

/** Session, lock and storage handling for both managers. Intents never supply or approve input. */
abstract class SessionActivity extends Activity {
    // Serialize disk operations across pauses, rotations and new instances of this activity.
    static final Executor WORK = Executors.newSingleThreadExecutor();

    interface Task {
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
    ManagerSession session;
    boolean busy;
    private AlertDialog deletion;
    EditText config;
    Button validate, save, discard;
    TextView status, review;
    LinearLayout profiles;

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
        findViewById(R.id.up).setOnClickListener(v -> finish());
        config = findViewById(R.id.config);
        status = findViewById(R.id.status);
        review = findViewById(R.id.review);
        validate = findViewById(R.id.validate);
        save = findViewById(R.id.save);
        discard = findViewById(R.id.discard);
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

    final void notice(String text, boolean error) {
        status.setText(text);
        status.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
        status.setTextColor(getColor(error ? R.color.danger : R.color.active));
        if (error) top();
    }

    final void top() {
        ScrollView scroll = findViewById(R.id.scroll);
        scroll.post(() -> scroll.scrollTo(0, 0));
    }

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

    void working() {
        notice(getString(R.string.working), false);
    }

    boolean failed(int result) {
        return result == R.string.changed;
    }

    // The main thread reads the model only between tasks. A paused activity cannot enqueue
    // more work or accept a late completion, including validation from a previous foreground.
    final void submit(Task task) {
        Object token = foreground;
        if (token == null || busy || isFinishing() || !unlocked()) return;
        busy = true;
        config.setEnabled(false);
        validate.setEnabled(false);
        save.setEnabled(false);
        discard.setEnabled(false);
        working();
        ManagerSession previous = session;
        WORK.execute(
                () -> {
                    if (foreground != token || !unlocked()) return;
                    ManagerSession model = previous;
                    String notice;
                    boolean error = true;
                    try {
                        if (task == null) {
                            model = openSession();
                            notice = getString(R.string.ready);
                            error = false;
                        } else {
                            int result = task.run(model);
                            notice = getString(result);
                            error = failed(result);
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
                    boolean failed = error;
                    runOnUiThread(
                            () -> {
                                if (foreground != token || isFinishing()) return;
                                if (!unlocked()) {
                                    finish();
                                    return;
                                }
                                session = completed;
                                busy = false;
                                render(message, failed);
                            });
                });
    }

    /** Show the current session, or only the message when storage could not be opened. */
    abstract void render(String message, boolean error);

    final void confirmDeletion(String message, Task task) {
        deletion =
                new AlertDialog.Builder(this)
                        .setMessage(message)
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(
                                R.string.delete,
                                (dialog, which) -> {
                                    if (dialog == deletion
                                            && deletion.getWindow()
                                                    .getDecorView()
                                                    .hasWindowFocus()) {
                                        submit(task);
                                    }
                                })
                        .create();
        deletion.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        deletion.show();
        deletion.getButton(AlertDialog.BUTTON_POSITIVE).setTextColor(getColor(R.color.danger));
        deletion.getButton(AlertDialog.BUTTON_POSITIVE).setFilterTouchesWhenObscured(true);
    }
}
