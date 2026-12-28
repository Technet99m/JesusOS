package org.jesusos.assistant;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ActionMode;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.view.textclassifier.TextClassifier;
import android.widget.EditText;
import android.widget.TextView;
import android.window.OnBackInvokedDispatcher;
import org.jesusos.assistant.LockAskRequest.State;

/**
 * An empty composer that SystemUI opens over the lock screen. It never reads extras, saved threads
 * or anything else private. A question leaves this screen only after Android itself has unlocked
 * the phone, and at most once. After that the request keeps running behind other apps, because it
 * may be using them, until Stop, Back or the phone locks. The answer waits here and never opens
 * this screen by itself or shows over the lock screen.
 */
public final class LockAskActivity extends Activity {
    static final String ACTION = "org.jesusos.assistant.LOCK_ASK";

    private static final long POLL_MS = 50;
    private static final long LOCK_CHECK_MS = 500;
    // The keyguard and window focus can lag behind Android's result.
    private static final long SETTLE_MS = 3_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** Kept across a configuration change. */
    private static final class Retained {
        final LockAskRequest request = new LockAskRequest(SystemClock.elapsedRealtime());
        LockAskActivity screen;
        int message;
    }

    private Retained retained;
    private LockAskRequest request;
    private EditText input;
    private boolean registered, resumed, askAgain;
    private long settleBy;

    private final Runnable expire =
            () -> {
                if (request.expired(SystemClock.elapsedRealtime())) finish();
                else scheduleExpiry();
            };
    private final Runnable poll = this::poll;
    private final BroadcastReceiver ended =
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
        retained = (Retained) getLastNonConfigurationInstance();
        // Saved state without a retained request means the process died with the text.
        if (!ACTION.equals(getIntent().getAction()) || (retained == null && state != null)) {
            setShowWhenLocked(false);
            finish();
            return;
        }
        if (retained == null) retained = new Retained();
        retained.screen = this;
        request = retained.request;
        askAgain = request.state() == State.UNLOCKING;
        setShowWhenLocked(beforeUnlock());

        IntentFilter filter = new IntentFilter(AgentMode.ACTION_STOP);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(ended, filter, RECEIVER_NOT_EXPORTED);
        registered = true;
        setContentView(R.layout.lock_ask);
        fitSystemBars();
        input = findViewById(R.id.lock_ask_input);
        input.setText(request.question());
        input.setSelection(input.length());
        input.setTextClassifier(TextClassifier.NO_OP);
        input.setCustomSelectionActionModeCallback(new EditActions());
        input.setCustomInsertionActionModeCallback(new EditActions());
        input.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int at, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int at, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {
                        request.edit(s.toString(), SystemClock.elapsedRealtime());
                        retained.message = 0;
                        render();
                    }
                });
        findViewById(R.id.lock_ask_send).setOnClickListener(view -> submit());
        // Not limited by covered touches, because stopping is always safe.
        findViewById(R.id.lock_ask_stop).setOnClickListener(view -> finish());
        findViewById(R.id.lock_ask_close).setOnClickListener(view -> finish());
        // Back must end the request, not only move this task behind Home.
        getOnBackInvokedDispatcher()
                .registerOnBackInvokedCallback(
                        OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::finish);
        if (request.state() == State.EDITING) input.requestFocus();
        scheduleExpiry();
        render();
    }

    /** Opening the composer again never replaces or adds text. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return isFinishing() ? null : retained;
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        resumed = true;
        if (closeIfLockedAfterSending()) return;
        if (!beforeUnlock()) {
            schedulePoll(LOCK_CHECK_MS);
        } else if (request.state() == State.UNLOCKING) {
            // Android drops the callback of a destroyed activity, so a new one has to ask.
            if (askAgain) unlock();
            else schedulePoll(0);
        }
        askAgain = false;
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // The unlock screen takes focus too, so losing it is not a cancel.
        if (request != null && !isFinishing()) closeIfLockedAfterSending();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (isChangingConfigurations() || isFinishing()) return;
        if (beforeUnlock()) finish();
        else closeIfLockedAfterSending();
    }

    /** Leaves nothing in Recents. */
    @Override
    public void finish() {
        close();
        finishAndRemoveTask();
    }

    @Override
    protected void onDestroy() {
        MAIN.removeCallbacks(expire);
        MAIN.removeCallbacks(poll);
        if (registered) unregisterReceiver(ended);
        if (!isChangingConfigurations()) close();
        super.onDestroy();
    }

    private void close() {
        MAIN.removeCallbacks(expire);
        MAIN.removeCallbacks(poll);
        if (request == null || retained.screen != this) return;
        retained.screen = null;
        request.close();
        if (input != null) {
            input.setText("");
            text(R.id.lock_ask_answer, "");
        }
    }

    private void submit() {
        if (!resumed || !hasWindowFocus() || request.state() != State.EDITING) return;
        // Without a PIN, pattern or password, dismissing the lock screen proves nothing.
        if (!getSystemService(KeyguardManager.class).isDeviceSecure()) {
            retained.message = R.string.lock_ask_not_secure;
            render();
            return;
        }
        if (!request.submit(SystemClock.elapsedRealtime())) return;
        retained.message = 0;
        getWindow().getInsetsController().hide(WindowInsets.Type.ime());
        scheduleExpiry();
        render();
        unlock();
    }

    private void unlock() {
        settleBy = 0;
        int attempt = request.attempt();
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        if (lock.isKeyguardLocked() || lock.isDeviceLocked()) {
            lock.requestDismissKeyguard(
                    this,
                    new KeyguardManager.KeyguardDismissCallback() {
                        @Override
                        public void onDismissSucceeded() {
                            settle(attempt);
                        }

                        /** Also called if the phone was unlocked just before the request. */
                        @Override
                        public void onDismissError() {
                            settle(attempt);
                        }

                        @Override
                        public void onDismissCancelled() {
                            stayLocked(attempt, R.string.lock_ask_cancelled);
                        }
                    });
        } else {
            settle(attempt);
        }
        // Android gives no result at all if the lock screen is already on its way out.
        schedulePoll(0);
    }

    private void settle(int attempt) {
        if (retained.screen != this || !request.waiting(attempt)) return;
        settleBy = SystemClock.elapsedRealtime() + SETTLE_MS;
        schedulePoll(0);
    }

    private void stayLocked(int attempt, int message) {
        if (retained.screen != this) return;
        if (!request.release(attempt, SystemClock.elapsedRealtime())) return;
        MAIN.removeCallbacks(poll);
        retained.message = message;
        scheduleExpiry();
        render();
    }

    private void poll() {
        if (retained.screen != this) return;
        if (!beforeUnlock()) {
            // Locking doesn't always turn the screen off, and there is no public callback for it.
            if (!closeIfLockedAfterSending()) schedulePoll(LOCK_CHECK_MS);
            return;
        }
        if (request.state() != State.UNLOCKING) return;
        long now = SystemClock.elapsedRealtime();
        if (request.expired(now)) {
            finish();
        } else if (settleBy != 0 && resumed && hasWindowFocus() && unlocked()) {
            send(now);
        } else if (settleBy != 0 && now >= settleBy) {
            stayLocked(request.attempt(), R.string.lock_ask_failed);
        } else {
            schedulePoll(POLL_MS);
        }
    }

    private void send(long now) {
        String question = request.take(now);
        if (question == null) return;
        MAIN.removeCallbacks(expire);
        // From here on the lock screen covers this activity.
        setShowWhenLocked(false);
        render();
        Retained owner = retained;
        AskDispatch.Call call = null;
        try {
            call =
                    AskDispatch.start(
                            this,
                            question,
                            answer -> MAIN.post(() -> answered(owner, answer.text)));
        } catch (RuntimeException failed) {
            // Not logged, because the message can include the question.
        }
        AskDispatch.Call started = call;
        owner.request.started(started == null ? null : started::stop);
        // Never retried, because it could have started before it failed.
        if (started == null && owner.request.answered(getString(R.string.lock_ask_not_started))) {
            render();
        }
        if (owner.screen == this) schedulePoll(LOCK_CHECK_MS);
    }

    private static void answered(Retained owner, String answer) {
        LockAskActivity screen = owner.screen;
        if (screen == null) return;
        if (!screen.unlocked()) {
            screen.finish();
        } else if (owner.request.answered(answer)) {
            screen.render();
        }
    }

    /** Whether Android has unlocked the phone for this user, who is the one using it. */
    private boolean unlocked() {
        KeyguardManager lock = getSystemService(KeyguardManager.class);
        UserManager user = getSystemService(UserManager.class);
        return lock.isDeviceSecure()
                && !lock.isKeyguardLocked()
                && !lock.isDeviceLocked()
                && getSystemService(PowerManager.class).isInteractive()
                && user.isUserUnlocked()
                && user.isUserForeground();
    }

    private boolean beforeUnlock() {
        return request.state() == State.EDITING || request.state() == State.UNLOCKING;
    }

    private boolean closeIfLockedAfterSending() {
        if (beforeUnlock() || unlocked()) return false;
        finish();
        return true;
    }

    private void schedulePoll(long delay) {
        MAIN.removeCallbacks(poll);
        MAIN.postDelayed(poll, delay);
    }

    private void scheduleExpiry() {
        MAIN.removeCallbacks(expire);
        long remaining = request.remaining(SystemClock.elapsedRealtime());
        if (remaining >= 0) MAIN.postDelayed(expire, remaining);
    }

    private void render() {
        State state = request.state();
        if (state == State.CLOSED) return;
        boolean editing = state == State.EDITING;
        input.setEnabled(editing);
        View send = findViewById(R.id.lock_ask_send);
        send.setEnabled(editing && !request.question().trim().isEmpty());
        send.setVisibility(beforeUnlock() ? View.VISIBLE : View.GONE);

        findViewById(R.id.lock_ask_stop)
                .setVisibility(state == State.SENT ? View.VISIBLE : View.GONE);

        boolean answered = state == State.ANSWERED;
        boolean empty = answered && request.answer().trim().isEmpty();
        int status = 0;
        if (editing) status = retained.message == 0 ? R.string.lock_ask_note : retained.message;
        else if (state == State.UNLOCKING) status = R.string.lock_ask_unlocking;
        else if (state == State.SENT) status = R.string.lock_ask_working;
        else if (empty) status = R.string.lock_ask_empty;
        text(R.id.lock_ask_status, status == 0 ? "" : getString(status));
        findViewById(R.id.lock_ask_status).setVisibility(status == 0 ? View.GONE : View.VISIBLE);
        text(R.id.lock_ask_answer, request.answer());
        findViewById(R.id.lock_ask_answer)
                .setVisibility(answered && !empty ? View.VISIBLE : View.GONE);
    }

    /** Skips unchanged text, which a screen reader would announce again. */
    private void text(int id, String value) {
        TextView view = findViewById(id);
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        findViewById(R.id.lock_ask_root)
                .setOnApplyWindowInsetsListener(
                        (view, insets) -> {
                            Insets bars =
                                    insets.getInsets(
                                            WindowInsets.Type.systemBars()
                                                    | WindowInsets.Type.ime()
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

    /** Leaves out text actions that would pass the draft to another app. */
    private static final class EditActions implements ActionMode.Callback {
        @Override
        public boolean onCreateActionMode(ActionMode mode, Menu menu) {
            return true;
        }

        @Override
        public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
            boolean changed = false;
            for (int i = menu.size() - 1; i >= 0; i--) {
                int id = menu.getItem(i).getItemId();
                if (id != android.R.id.selectAll
                        && id != android.R.id.cut
                        && id != android.R.id.copy) {
                    menu.removeItem(id);
                    changed = true;
                }
            }
            return changed;
        }

        @Override
        public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
            return false;
        }

        @Override
        public void onDestroyActionMode(ActionMode mode) {}
    }
}
