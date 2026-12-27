package org.jesusos.assistant;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Insets;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.Arrays;
import java.util.function.Consumer;

/**
 * Asks a question about one photo handed over by the preinstalled camera. The photo stays in memory
 * and is only sent when the user taps Send. This never opens the camera itself. For a new photo it
 * finishes with a result, and the camera may start it again.
 */
public final class CameraAskActivity extends Activity {
    static final String ACTION = "org.jesusos.assistant.CAMERA_ASK";
    static final String REFRESH = "org.jesusos.assistant.REFRESH_FRAME";
    static final String FRAME = "frame";
    static final String SESSION = "session";

    private static final String CAMERA = "org.lineageos.aperture";
    private static final int MAX_BYTES = 300 * 1024;
    private static final int MAX_EDGE = 1024;
    private static final long ANSWER_MS = 300_000;

    /** Survives an activity restart in memory. A request in progress never does. */
    private static final class Held {
        final byte[] jpeg;
        final String askedQuestion, answer, draft;
        final boolean include, interrupted;

        Held(
                byte[] jpeg,
                String askedQuestion,
                String answer,
                String draft,
                boolean include,
                boolean interrupted) {
            this.jpeg = jpeg;
            this.askedQuestion = askedQuestion;
            this.answer = answer;
            this.draft = draft;
            this.include = include;
            this.interrupted = interrupted;
        }
    }

    private final Runnable timeout = () -> stopRequest(R.string.camera_ask_no_answer);
    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    finish();
                }
            };
    private final BroadcastReceiver agentStopped =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (agentShown) stopRequest(R.string.camera_ask_stopped);
                    render();
                }
            };
    private ScrollView scroll;
    private ImageView image;
    private EditText question;
    private CheckBox include;
    private byte[] jpeg;
    private Bitmap bitmap;
    // The last answered turn, or empty.
    private String askedQuestion = "", answer = "";
    // Identifies the request in progress. An answer for another token is dropped.
    private Object request;
    private Runnable cancel;
    private int notice;
    private boolean resumed, registered;
    // The destination on screen. While waiting, the one the request was sent to.
    private boolean agentShown;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        // Checked before reading any extras.
        if (!AssistActivity.unlocked(this)
                || !getSystemService(UserManager.class).isSystemUser()
                || !fromCamera()) {
            finish();
            return;
        }
        Held held = (Held) getLastNonConfigurationInstance();
        CameraAskSession session = null;
        if (held != null) {
            jpeg = held.jpeg;
        } else if (state == null) {
            jpeg = getIntent().getByteArrayExtra(FRAME);
            // Any stored session is used up here, even if this photo doesn't continue it.
            String token = getIntent().getStringExtra(SESSION);
            session = CameraAskSession.take(token, SystemClock.elapsedRealtime());
            if (token != null && session == null) notice = R.string.camera_ask_session_ended;
        }
        // Otherwise Android restarted the app, and an old photo isn't shown again.
        setIntent(new Intent(ACTION));
        bitmap = decode(jpeg);
        if (bitmap == null) {
            finish();
            return;
        }
        registerReceiver(
                screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
        registerReceiver(
                agentStopped, new IntentFilter(AgentMode.ACTION_STOP), RECEIVER_NOT_EXPORTED);
        registered = true;

        setContentView(R.layout.camera_ask);
        fitSystemBars();
        scroll = findViewById(R.id.camera_ask_scroll);
        image = findViewById(R.id.camera_ask_image);
        question = findViewById(R.id.camera_ask_question);
        include = findViewById(R.id.camera_ask_include);
        image.setImageBitmap(bitmap);
        rejectCoveredTouches(include);
        on(R.id.camera_ask_send, this::send);
        on(R.id.camera_ask_refresh, this::refresh);
        // Stopping and closing are always safe.
        findViewById(R.id.camera_ask_cancel)
                .setOnClickListener(view -> stopRequest(R.string.camera_ask_stopped));
        findViewById(R.id.camera_ask_close).setOnClickListener(view -> finish());

        if (held != null) {
            askedQuestion = held.askedQuestion;
            answer = held.answer;
            include.setChecked(held.include);
            question.setText(held.draft);
            if (held.interrupted) notice = R.string.camera_ask_stopped;
        } else if (session != null) {
            askedQuestion = session.question;
            answer = session.answer;
            include.setChecked(session.include);
            question.setText(session.draft);
        }
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = AssistActivity.unlocked(this);
        // Agent mode can change while this screen is in the background.
        if (resumed) render();
    }

    @Override
    protected void onStop() {
        super.onStop();
        if (!isChangingConfigurations() && !isFinishing()) finish();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        if (scroll == null || isFinishing()) return null;
        Held held =
                new Held(
                        jpeg,
                        askedQuestion,
                        answer,
                        question.getText().toString(),
                        include.isChecked(),
                        request != null);
        // The next instance owns it now, so onDestroy doesn't wipe it.
        jpeg = null;
        return held;
    }

    @Override
    public void finish() {
        stopRequest(0);
        super.finish();
    }

    @Override
    protected void onDestroy() {
        stopRequest(0);
        if (registered) {
            unregisterReceiver(screenOff);
            unregisterReceiver(agentStopped);
        }
        if (image != null) image.setImageDrawable(null);
        if (bitmap != null) bitmap.recycle();
        bitmap = null;
        if (jpeg != null) Arrays.fill(jpeg, (byte) 0);
        jpeg = null;
        super.onDestroy();
    }

    /**
     * Android reports who will get this activity's result, so an app can't claim to be the camera.
     * A package with the same name that isn't part of the system image is refused.
     */
    private boolean fromCamera() {
        if (!ACTION.equals(getIntent().getAction()) || !CAMERA.equals(getCallingPackage())) {
            return false;
        }
        try {
            ApplicationInfo camera =
                    getPackageManager()
                            .getApplicationInfo(
                                    CAMERA,
                                    PackageManager.ApplicationInfoFlags.of(
                                            PackageManager.MATCH_SYSTEM_ONLY));
            return camera.enabled && (camera.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
        } catch (PackageManager.NameNotFoundException missing) {
            return false;
        }
    }

    /** The pixels of a JPEG within the agreed limits, or null. Nothing is resized. */
    private static Bitmap decode(byte[] data) {
        if (data == null || data.length == 0 || data.length > MAX_BYTES) return null;
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inScaled = false;
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, options);
            if (!"image/jpeg".equals(options.outMimeType)
                    || options.outWidth < 1
                    || options.outHeight < 1
                    || Math.max(options.outWidth, options.outHeight) > MAX_EDGE) return null;
            options.inJustDecodeBounds = false;
            return BitmapFactory.decodeByteArray(data, 0, data.length, options);
        } catch (RuntimeException | OutOfMemoryError unreadable) {
            return null;
        }
    }

    private boolean ready() {
        return resumed && !isFinishing() && hasWindowFocus() && AssistActivity.unlocked(this);
    }

    private void on(int id, Runnable action) {
        View button = findViewById(id);
        rejectCoveredTouches(button);
        button.setOnClickListener(
                view -> {
                    if (ready()) action.run();
                });
    }

    /** filterTouchesWhenObscured only covers the touched point, not a partly covered window. */
    private static void rejectCoveredTouches(View target) {
        target.setOnTouchListener(
                (view, event) -> {
                    int covered =
                            MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                    | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
                    if ((event.getFlags() & covered) == 0) return false;
                    view.setPressed(false);
                    return true;
                });
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        findViewById(R.id.camera_ask_root)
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

    // Request

    private void send() {
        if (request != null || jpeg == null) return;
        String asked = question.getText().toString().trim();
        if (CameraAskSession.blank(asked)) {
            show(R.string.camera_ask_question_missing);
            return;
        }
        if (AgentMode.enabled(this) != agentShown) {
            show(R.string.camera_ask_destination_changed);
            return;
        }
        boolean earlier = include.isChecked() && !answer.isEmpty();
        Object token = new Object();
        request = token;
        notice = 0;
        getWindow().getInsetsController().hide(WindowInsets.Type.ime());
        render();
        Runnable stop = null;
        try {
            // A copy, because this screen wipes its own when it closes.
            byte[] copy = jpeg.clone();
            Consumer<AskDispatch.Reply> onAnswer =
                    reply -> runOnUiThread(() -> answered(token, asked, reply));
            stop =
                    earlier
                            ? AskDispatch.start(this, asked, copy, askedQuestion, answer, onAnswer)
                            : AskDispatch.start(this, asked, copy, onAnswer);
        } catch (RuntimeException failed) {
            // Not logged, because the message can include the question.
        }
        // It may have been answered, or this screen closed, before start returned.
        if (request != token) {
            if (stop != null && isFinishing()) stop.run();
            return;
        }
        if (stop == null) {
            request = null;
            show(R.string.camera_ask_not_sent);
            return;
        }
        cancel = stop;
        scroll.postDelayed(timeout, ANSWER_MS);
    }

    private void answered(Object token, String asked, AskDispatch.Reply response) {
        if (request != token || isFinishing() || isDestroyed()) return;
        scroll.removeCallbacks(timeout);
        request = null;
        cancel = null;
        if (response.notice != 0) {
            show(response.notice);
            return;
        }
        String reply = response.text;
        if (reply == null || CameraAskSession.blank(reply)) {
            show(R.string.camera_ask_no_answer);
            return;
        }
        askedQuestion = asked;
        answer = CameraAskSession.clip(reply.trim(), CameraAskSession.MAX_ANSWER);
        include.setChecked(true);
        question.setText("");
        notice = 0;
        render();
        View turn = findViewById(R.id.camera_ask_turn);
        scroll.post(() -> scroll.smoothScrollTo(0, turn.getTop()));
    }

    /** Stops waiting. The question stays in the field, and a late answer is dropped. */
    private void stopRequest(int reason) {
        if (request == null) return;
        Runnable stop = cancel;
        request = null;
        cancel = null;
        scroll.removeCallbacks(timeout);
        if (stop != null) {
            try {
                stop.run();
            } catch (RuntimeException failed) {
                // The answer is dropped either way.
            }
        }
        if (reason != 0) show(reason);
    }

    /** Hands back to the camera for a new photo. Only the text is kept, and only briefly. */
    private void refresh() {
        if (request != null) return;
        String token =
                CameraAskSession.store(
                        askedQuestion,
                        answer,
                        include.isChecked(),
                        question.getText().toString(),
                        SystemClock.elapsedRealtime());
        new Handler(Looper.getMainLooper())
                .postDelayed(
                        () -> CameraAskSession.expire(SystemClock.elapsedRealtime()),
                        CameraAskSession.TTL_MS);
        setResult(RESULT_OK, new Intent(REFRESH).putExtra(SESSION, token));
        finish();
    }

    // Views

    private void show(int message) {
        notice = message;
        render();
        scroll.post(() -> scroll.smoothScrollTo(0, 0));
    }

    private void render() {
        boolean waiting = request != null;
        boolean answered = !answer.isEmpty();
        if (!waiting) agentShown = AgentMode.enabled(this);
        text(
                R.id.camera_ask_destination,
                getString(
                        agentShown
                                ? R.string.camera_ask_destination_agent
                                : R.string.camera_ask_destination_phone));
        text(R.id.camera_ask_notice, notice == 0 ? "" : getString(notice));
        visible(R.id.camera_ask_notice, notice != 0);
        visible(R.id.camera_ask_turn, answered);
        text(R.id.camera_ask_asked, askedQuestion);
        text(R.id.camera_ask_answer, answer);
        visible(R.id.camera_ask_include, answered);
        include.setEnabled(!waiting);
        question.setEnabled(!waiting);
        question.setHint(
                answered ? R.string.camera_ask_followup_hint : R.string.camera_ask_question_hint);
        visible(R.id.camera_ask_note, !waiting);
        visible(R.id.camera_ask_actions, !waiting);
        visible(R.id.camera_ask_waiting, waiting);
        // Bounded by the answer timeout. A deliberate lock still closes this screen.
        scroll.setKeepScreenOn(waiting);
    }

    private void text(int id, String value) {
        TextView view = findViewById(id);
        // Setting the same text again would repeat it in a screen reader.
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void visible(int id, boolean shown) {
        findViewById(id).setVisibility(shown ? View.VISIBLE : View.GONE);
    }
}
