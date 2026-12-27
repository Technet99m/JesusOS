package org.jesusos.assistant;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.TextView;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Signs T3 Code on this phone in to OpenAI with a device code. Nothing is sent until the user taps
 * Start sign-in. The user enters the code in a browser on another device, so this screen never
 * opens an address. The code stays in memory and is never logged, saved or copied. It is dropped
 * when the phone locks or the screen closes, which also closes the connection. Switching to another
 * app keeps the sign-in going, because the user may need an authenticator app.
 */
public final class ProviderLoginActivity extends Activity {
    private static final int OWNER = 5901;
    private static final LocalSocketAddress SERVICE =
            new LocalSocketAddress("org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT);
    private static final byte[] REQUEST =
            "{\"operation\":\"login\"}\n".getBytes(StandardCharsets.UTF_8);
    // The service may wait for an earlier sign-in to stop, then needs a few slow calls.
    private static final int REPLY_MS = 160_000;
    // Longer than a code should last, so the service normally reports the expiry first.
    private static final int CODE_MS = 16 * 60_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** One line from the service. Anything but the exact expected shape is refused. */
    static final class Reply {
        private static final int MAX_LINE = 1024;
        private static final List<String> OFFICIAL =
                List.of("https://auth.openai.com/codex/device", "https://chatgpt.com/codex/device");
        private static final Pattern CODE = Pattern.compile("[A-Z0-9]{3,8}(-[A-Z0-9]{3,8}){1,2}");

        /** Both null in the final reply. */
        final String url, code;

        final boolean signedIn;

        private Reply(String url, String code, boolean signedIn) {
            this.url = url;
            this.code = code;
            this.signedIn = signedIn;
        }

        static Reply read(InputStream in) throws IOException, JSONException {
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            for (int next; (next = in.read()) != '\n'; ) {
                if (next < 0 || line.size() == MAX_LINE) throw new IOException();
                line.write(next);
            }
            return parse(new String(line.toByteArray(), StandardCharsets.UTF_8));
        }

        static Reply parse(String line) throws IOException, JSONException {
            JSONObject json = new JSONObject(line);
            Object signedIn = json.opt("signedIn");
            if (json.length() == 1 && signedIn instanceof Boolean) {
                return new Reply(null, null, (Boolean) signedIn);
            }
            Object url = json.opt("url"), code = json.opt("code");
            if (json.length() != 2
                    || !(url instanceof String)
                    || !(code instanceof String)
                    || !OFFICIAL.contains(url)
                    || !CODE.matcher((String) code).matches()) {
                throw new IOException();
            }
            return new Reply((String) url, (String) code, false);
        }
    }

    /** Kept across rotation. Main thread only. */
    private static final class Session {
        ProviderLoginActivity screen;
        Call call;
        Reply shown;
        boolean done;
        int notice;
        private final Runnable expired = () -> end(R.string.provider_login_timeout);

        void start(Context app) {
            if (call != null || done) return;
            notice = 0;
            call = new Call(this, app);
            MAIN.postDelayed(expired, REPLY_MS);
            call.start();
            changed();
        }

        void onCode(Call from, Reply reply) {
            if (from != call) return;
            shown = reply;
            MAIN.removeCallbacks(expired);
            MAIN.postDelayed(expired, CODE_MS);
            changed();
        }

        void onEnd(Call from, boolean signedIn, int problem) {
            if (from != call) return;
            done = signedIn;
            end(problem);
        }

        /** Forgets the code and closes the connection. Safe to repeat. */
        void end(int reason) {
            if (call == null) return;
            MAIN.removeCallbacks(expired);
            call.cancel();
            call = null;
            shown = null;
            notice = reason;
            changed();
        }

        private void changed() {
            if (screen != null) screen.render();
        }
    }

    /** One connection with one request. Never touches views. */
    private static final class Call extends Thread {
        private final Session session;
        private final Context app;
        private final LocalSocket socket = new LocalSocket();
        // Guarded by this.
        private boolean cancelled, closed;

        Call(Session session, Context app) {
            super("provider-login");
            this.session = session;
            this.app = app;
        }

        /** Closing alone wouldn't wake a blocked read. */
        synchronized void cancel() {
            cancelled = true;
            if (closed) return;
            try {
                socket.shutdownInput();
            } catch (IOException notConnected) {
                // The flag stops it before it sends anything.
            }
            try {
                socket.shutdownOutput();
            } catch (IOException notConnected) {
                // As above.
            }
        }

        private synchronized boolean cancelled() {
            return cancelled;
        }

        private synchronized void close() {
            closed = true;
            try {
                socket.close();
            } catch (IOException ignored) {
                // Nothing is left to release.
            }
        }

        @Override
        public void run() {
            boolean signedIn = false;
            int problem;
            try {
                problem = connect();
                if (problem == 0) {
                    signedIn = exchange();
                    if (!signedIn) problem = R.string.provider_login_refused;
                }
            } catch (JSONException | IOException | RuntimeException failure) {
                // Not logged, because the message can quote the reply.
                problem = R.string.provider_login_lost;
            } finally {
                close();
            }
            boolean result = signedIn;
            int reason = problem;
            MAIN.post(() -> session.onEnd(this, result, reason));
        }

        /** Returns 0 once connected to the real service. */
        private int connect() throws IOException {
            if (!allowed(app)) return R.string.provider_login_blocked;
            if (cancelled()) return R.string.provider_login_cancelled;
            try {
                socket.connect(SERVICE);
            } catch (IOException unreachable) {
                return R.string.provider_login_missing;
            }
            // Any app can claim an abstract name, so check who is listening before sending.
            Credentials peer = socket.getPeerCredentials();
            if (peer == null || peer.getUid() != OWNER) return R.string.provider_login_blocked;
            return cancelled() ? R.string.provider_login_cancelled : 0;
        }

        private boolean exchange() throws IOException, JSONException {
            // The session's own timer normally ends the wait first.
            socket.setSoTimeout(CODE_MS);
            socket.getOutputStream().write(REQUEST);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            Reply reply = Reply.read(in);
            if (reply.code != null) {
                Reply code = reply;
                MAIN.post(() -> session.onCode(this, code));
                reply = Reply.read(in);
                if (reply.code != null) throw new IOException();
            }
            return reply.signedIn;
        }
    }

    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    session.end(R.string.provider_login_locked);
                }
            };

    private Session session;
    private boolean resumed;

    /** The same limits as T3Runtime, and the phone must not be locked. */
    private static boolean allowed(Context context) {
        UserManager users = context.getSystemService(UserManager.class);
        return "lineage_sdk_phone_x86_64".equals(Build.PRODUCT)
                && "userdebug".equals(Build.TYPE)
                && (context.getApplicationInfo().flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && users.isSystemUser()
                && users.isUserUnlocked()
                && !locked(context);
    }

    private static boolean locked(Context context) {
        KeyguardManager lock = context.getSystemService(KeyguardManager.class);
        return lock.isDeviceLocked() || lock.isKeyguardLocked();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        Object retained = getLastNonConfigurationInstance();
        session = retained instanceof Session ? (Session) retained : new Session();
        session.screen = this;
        registerReceiver(
                screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
        setContentView(R.layout.provider_login);
        fitSystemBars();

        View start = findViewById(R.id.provider_login_start);
        // filterTouchesWhenObscured doesn't cover a partly covered window.
        start.setOnTouchListener(
                (view, event) -> {
                    int covered =
                            MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                    | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
                    if ((event.getFlags() & covered) == 0) return false;
                    view.setPressed(false);
                    return true;
                });
        start.setOnClickListener(
                view -> {
                    if (resumed && hasWindowFocus() && !locked(this)) {
                        session.start(getApplicationContext());
                    }
                });
        findViewById(R.id.provider_login_cancel)
                .setOnClickListener(view -> session.end(R.string.provider_login_cancelled));
        findViewById(R.id.provider_login_done).setOnClickListener(view -> finish());
        findViewById(R.id.provider_login_close).setOnClickListener(view -> finish());
        render();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    protected void onStop() {
        // The phone can lock without turning the display off.
        if (locked(this)) session.end(R.string.provider_login_locked);
        else if (!isChangingConfigurations()) session.end(R.string.provider_login_cancelled);
        super.onStop();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return session;
    }

    @Override
    public void finish() {
        session.end(R.string.provider_login_cancelled);
        super.finish();
    }

    @Override
    protected void onDestroy() {
        unregisterReceiver(screenOff);
        if (session.screen == this) session.screen = null;
        if (!isChangingConfigurations()) session.end(R.string.provider_login_cancelled);
        super.onDestroy();
    }

    private void render() {
        boolean busy = session.call != null;
        Reply reply = session.shown;
        if (session.done) setResult(RESULT_OK);

        TextView status = findViewById(R.id.provider_login_status);
        int state =
                session.done
                        ? R.string.provider_login_signed_in
                        : reply != null
                                ? R.string.provider_login_waiting
                                : busy
                                        ? R.string.provider_login_connecting
                                        : R.string.provider_login_idle;
        // An unchanged text would be announced again.
        if (!getString(state).contentEquals(status.getText())) status.setText(state);

        TextView notice = findViewById(R.id.provider_login_notice);
        boolean problem = !session.done && session.notice != 0;
        show(notice, problem);
        if (problem) notice.setText(session.notice);

        show(findViewById(R.id.provider_login_steps), reply != null);
        TextView url = findViewById(R.id.provider_login_url);
        url.setText(reply == null ? "" : reply.url);
        TextView code = findViewById(R.id.provider_login_code);
        code.setText(reply == null ? "" : reply.code);
        // Read out one character at a time.
        code.setContentDescription(reply == null ? null : String.join(" ", reply.code.split("")));

        TextView start = findViewById(R.id.provider_login_start);
        show(start, !busy && !session.done);
        start.setText(problem ? R.string.provider_login_retry : R.string.provider_login_start);
        show(findViewById(R.id.provider_login_cancel), busy);
        show(findViewById(R.id.provider_login_done), session.done);

        // Otherwise the display would time out, and end the sign-in, while the user is typing.
        int awake = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON;
        getWindow().setFlags(reply == null ? 0 : awake, awake);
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
