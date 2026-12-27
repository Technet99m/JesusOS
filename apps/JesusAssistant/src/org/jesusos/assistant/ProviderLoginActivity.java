package org.jesusos.assistant;

import android.app.Activity;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.os.Bundle;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.TextView;

/**
 * Signs T3 Code on this phone in to OpenAI with a device code. Nothing is sent until the user taps
 * Start sign-in. The user enters the code in a browser on another device, so this screen never
 * opens an address. {@link ProviderLoginSession} keeps the sign-in going when the user goes Home or
 * switches apps. Back, Close, Cancel and locking the phone end it.
 */
public final class ProviderLoginActivity extends Activity {
    private static final String ACTIVE = "active";

    private final ProviderLoginSession session = ProviderLoginSession.get();
    private boolean resumed;

    /**
     * Whether a sign-in is running, or ended with a result the user hasn't seen. The launcher
     * destroys this screen but not the sign-in, so T3Activity should then open it again. Main
     * thread only.
     */
    public static boolean pending() {
        return ProviderLoginSession.get().pending();
    }

    /** Changes with every successful sign-in, whoever opened this screen. Main thread only. */
    static int completed() {
        return ProviderLoginSession.get().completed();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        // On the test emulator only the code is secure, so a mirror can show the instructions.
        if (!ProviderLoginSession.testEmulator()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        }
        setRecentsScreenshotEnabled(false);
        if (state == null) {
            // A new screen doesn't start with an old result the user has already seen.
            if (!session.pending()) session.close();
        } else if (state.getBoolean(ACTIVE)) {
            session.interrupted();
        }
        setContentView(R.layout.provider_login);
        fitSystemBars();

        View start = findViewById(R.id.provider_login_start);
        View reveal = findViewById(R.id.provider_login_reveal);
        refuseCovered(start);
        refuseCovered(reveal);
        start.setOnClickListener(
                view -> {
                    if (usable()) session.start(this);
                });
        reveal.setOnClickListener(
                view -> {
                    if (!session.revealed && !usable()) return;
                    session.revealed = !session.revealed;
                    render();
                });
        findViewById(R.id.provider_login_cancel)
                .setOnClickListener(view -> session.end(R.string.provider_login_cancelled));
        findViewById(R.id.provider_login_done).setOnClickListener(view -> finish());
        findViewById(R.id.provider_login_close).setOnClickListener(view -> finish());
        render();
    }

    boolean inFront() {
        return resumed;
    }

    private boolean usable() {
        return resumed && hasWindowFocus() && !ProviderLoginSession.locked(this);
    }

    /** filterTouchesWhenObscured doesn't cover a partly covered window. */
    private static void refuseCovered(View button) {
        button.setOnTouchListener(
                (view, event) -> {
                    int covered =
                            MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                    | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
                    if ((event.getFlags() & covered) == 0) return false;
                    view.setPressed(false);
                    return true;
                });
    }

    @Override
    protected void onStart() {
        super.onStart();
        // T3 and Agents can each have a sign-in screen in their task.
        session.screen = this;
        session.endIfLocked();
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        session.screen = this;
        session.seen();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        session.endIfLocked();
        // Every return to this screen starts with the code hidden from mirrors.
        if (session.screen == this && !isChangingConfigurations()) {
            session.revealed = false;
            render();
        }
        super.onStop();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        // Only that a sign-in was running. The code is never saved.
        state.putBoolean(ACTIVE, session.active());
    }

    /** Called for Back, Close and Done, but not when the launcher clears this screen. */
    @Override
    public void finish() {
        if (session.screen == this) {
            session.screen = null;
            session.close();
            showCode(null, false);
        }
        super.finish();
    }

    @Override
    protected void onDestroy() {
        if (session.screen == this) {
            session.screen = null;
            // A result the user has already seen must not greet them next time.
            if (isFinishing() && !session.pending()) session.close();
        }
        super.onDestroy();
    }

    void render() {
        boolean busy = session.active(), done = session.done();
        ProviderLoginSession.Reply reply = session.shown();
        if (done) setResult(RESULT_OK);

        TextView status = findViewById(R.id.provider_login_status);
        int state =
                done
                        ? R.string.provider_login_signed_in
                        : reply != null
                                ? R.string.provider_login_waiting
                                : busy
                                        ? R.string.provider_login_connecting
                                        : R.string.provider_login_idle;
        text(status, state);

        TextView notice = findViewById(R.id.provider_login_notice);
        boolean problem = session.notice() != 0;
        show(notice, problem);
        if (problem) text(notice, session.notice());

        // The steps replace the introduction, so the code fits without scrolling.
        show(findViewById(R.id.provider_login_intro), reply == null);
        show(findViewById(R.id.provider_login_steps), reply != null);
        TextView url = findViewById(R.id.provider_login_url);
        url.setText(reply == null ? "" : reply.url);

        boolean emulator = ProviderLoginSession.testEmulator();
        boolean revealed = emulator && session.revealed;
        showCode(reply == null ? null : reply.code, revealed);
        show(findViewById(R.id.provider_login_mirror), emulator && reply != null);
        text(
                findViewById(R.id.provider_login_mirror_note),
                revealed
                        ? R.string.provider_login_mirror_shown
                        : R.string.provider_login_mirror_hidden);
        text(
                findViewById(R.id.provider_login_reveal),
                revealed ? R.string.provider_login_hide : R.string.provider_login_reveal);

        TextView start = findViewById(R.id.provider_login_start);
        show(start, !busy && !done);
        text(start, problem ? R.string.provider_login_retry : R.string.provider_login_start);
        show(findViewById(R.id.provider_login_cancel), busy);
        show(findViewById(R.id.provider_login_done), done);

        // Otherwise the display would time out, and the lock would end the sign-in.
        int awake = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        getWindow().setFlags(busy ? awake : 0, awake);
    }

    /** Puts the code in the secure view, or in the plain one if it may appear on mirrors. */
    private void showCode(String code, boolean revealed) {
        // Read out one character at a time.
        String spoken = code == null ? null : String.join(" ", code.split(""));
        ProviderLoginCodeView secure = findViewById(R.id.provider_login_code_secure);
        secure.setCode(code == null || revealed ? "" : code);
        secure.setContentDescription(revealed ? null : spoken);
        show(secure, code != null && !revealed);
        TextView plain = findViewById(R.id.provider_login_code);
        plain.setText(code == null || !revealed ? "" : code);
        plain.setContentDescription(revealed ? spoken : null);
        show(plain, code != null && revealed);
    }

    /** Skips unchanged text, which a screen reader would announce again. */
    private void text(TextView view, int value) {
        if (!getString(value).contentEquals(view.getText())) view.setText(value);
    }

    private static void show(View view, boolean visible) {
        view.setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        findViewById(R.id.provider_login_root)
                .setOnApplyWindowInsetsListener(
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
}
