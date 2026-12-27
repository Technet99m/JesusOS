package org.jesusos.assistant;

import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.UserManager;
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
 * The one sign-in of this process. It outlives {@link ProviderLoginActivity}, because Android
 * destroys that screen when the user reopens T3 Code from the launcher. It ends when the user
 * cancels or closes the screen, on a timeout, when the phone locks, or with the process. The code
 * stays in memory and is never logged, saved or copied. Main thread only, except {@link Call}.
 */
final class ProviderLoginSession {
    private static final int OWNER = 5901;
    private static final LocalSocketAddress SERVICE =
            new LocalSocketAddress("org.jesusos.t3.v1", LocalSocketAddress.Namespace.ABSTRACT);
    private static final byte[] REQUEST =
            "{\"operation\":\"login\"}\n".getBytes(StandardCharsets.UTF_8);
    // The service may wait for an earlier sign-in to stop, then needs a few slow calls.
    private static final int REPLY_MS = 160_000;
    // Longer than a code should last, so the service normally reports the expiry first.
    private static final int CODE_MS = 16 * 60_000;
    // Android can freeze this process in the background. Once it thaws, an answer that arrived
    // meanwhile must win against a timer that also ran out.
    private static final int GRACE_MS = 2_000;
    private static final int LOCK_CHECK_MS = 1_000;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ProviderLoginSession CURRENT = new ProviderLoginSession();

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

    /** The screen that shows this sign-in, if there is one. */
    ProviderLoginActivity screen;

    /** The user's choice to show the code on mirrors. Test emulator only. */
    boolean revealed;

    private Context app;
    private Call call;
    private Reply shown;
    private boolean done;
    private int completed;
    private int notice;
    // It ended while its screen wasn't in front.
    private boolean unseen;

    private final Runnable timeout = () -> end(R.string.provider_login_timeout);
    private final Runnable expired = () -> MAIN.postDelayed(timeout, GRACE_MS);
    private final Runnable lockCheck = this::checkLock;
    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    // A phone with a secure lock locks a moment later. Don't wait for it.
                    if (context.getSystemService(KeyguardManager.class).isDeviceSecure()) {
                        end(R.string.provider_login_locked);
                    } else {
                        endIfLocked();
                    }
                }
            };

    private ProviderLoginSession() {}

    static ProviderLoginSession get() {
        return CURRENT;
    }

    boolean active() {
        return call != null;
    }

    /** Running, or ended with a result the user hasn't seen. */
    boolean pending() {
        endIfLocked();
        return call != null || unseen;
    }

    /** The address and code, or null. */
    Reply shown() {
        return shown;
    }

    /** How many sign-ins succeeded in this process. */
    int completed() {
        return completed;
    }

    boolean done() {
        return done;
    }

    /** Why it ended without a confirmed sign-in, or 0. */
    int notice() {
        return done ? 0 : notice;
    }

    void start(Context context) {
        if (call != null || done) return;
        app = context.getApplicationContext();
        notice = 0;
        unseen = false;
        revealed = false;
        call = new Call(this, app);
        app.registerReceiver(
                screenOff,
                new IntentFilter(Intent.ACTION_SCREEN_OFF),
                Context.RECEIVER_NOT_EXPORTED);
        MAIN.postDelayed(expired, REPLY_MS);
        MAIN.postDelayed(lockCheck, LOCK_CHECK_MS);
        call.start();
        changed();
    }

    /** The user is looking at the current state. */
    void seen() {
        unseen = false;
    }

    /** Android ended the process that ran the previous sign-in. */
    void interrupted() {
        if (call == null && !done && notice == 0) notice = R.string.provider_login_interrupted;
    }

    /** The user closed the screen. Ends the sign-in and forgets its result. */
    void close() {
        end(R.string.provider_login_cancelled);
        done = false;
        notice = 0;
        unseen = false;
    }

    /** Forgets the code and closes the connection. Safe to repeat. */
    void end(int reason) {
        if (call == null) return;
        MAIN.removeCallbacks(expired);
        MAIN.removeCallbacks(timeout);
        MAIN.removeCallbacks(lockCheck);
        app.unregisterReceiver(screenOff);
        call.cancel();
        call = null;
        shown = null;
        revealed = false;
        notice = reason;
        unseen = screen == null || !screen.inFront();
        changed();
    }

    /** The phone can lock without turning the display off. */
    void endIfLocked() {
        if (call != null && locked(app)) end(R.string.provider_login_locked);
    }

    private void checkLock() {
        endIfLocked();
        if (call != null) MAIN.postDelayed(lockCheck, LOCK_CHECK_MS);
    }

    private void onCode(Call from, Reply reply) {
        if (from != call) return;
        endIfLocked();
        if (call == null) return;
        shown = reply;
        MAIN.removeCallbacks(expired);
        MAIN.removeCallbacks(timeout);
        MAIN.postDelayed(expired, CODE_MS);
        changed();
    }

    private void onEnd(Call from, boolean signedIn, int problem) {
        if (from != call) return;
        done = signedIn;
        if (signedIn) completed++;
        end(problem);
    }

    private void changed() {
        if (screen != null) screen.render();
    }

    /** Whether this is the disposable test emulator, never a phone or a release build. */
    static boolean testEmulator() {
        return "lineage_sdk_phone_x86_64".equals(Build.PRODUCT)
                && "ranchu".equals(Build.HARDWARE)
                && "userdebug".equals(Build.TYPE);
    }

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

    static boolean locked(Context context) {
        KeyguardManager lock = context.getSystemService(KeyguardManager.class);
        return lock.isDeviceLocked() || lock.isKeyguardLocked();
    }

    /** One connection with one request. Never touches views. */
    private static final class Call extends Thread {
        private final ProviderLoginSession session;
        private final Context app;
        private final LocalSocket socket = new LocalSocket();
        // Guarded by this.
        private boolean cancelled, closed;

        Call(ProviderLoginSession session, Context app) {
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
}
