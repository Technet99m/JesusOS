package org.jesusos.assistant;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.graphics.Insets;
import android.net.Credentials;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.TextView;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Talks to the agent session that runs on this phone, over a local socket. Works only while {@link
 * AgentMode} is enabled and the phone is unlocked. Leaving for another app keeps a task running,
 * because the task may be using that app. Closing this screen, turning the display off or stopping
 * agent mode ends it. Prompts and replies stay in memory and are never logged.
 */
public final class LocalAgentActivity extends Activity {
    private static final String SOCKET = "org.jesusos.assistant.session.v1";
    private static final int RUNTIME_UID = 5901;
    private static final int MAX_PROMPT = 4000; // Same as maxLength in the layout.
    private static final int MAX_REQUEST = 32 * 1024;
    private static final int MAX_LINE = 64 * 1024;
    private static final int MAX_RESPONSE = 1024 * 1024;
    private static final int MAX_REPLY = 32_000;
    // Longest silence allowed. A task can be quiet while it uses the phone.
    private static final int SHORT_MS = 15_000, PHONE_MS = 60_000, TASK_MS = 300_000;
    private static final long HANDOVER_MS = 5_000;
    private static final long RENDER_MS = 100;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private enum Op {
        STATUS("status", SHORT_MS, R.string.local_agent_checking, 0),
        NEW("new", SHORT_MS, R.string.local_agent_starting, R.string.local_agent_started),
        RESUME("resume", SHORT_MS, R.string.local_agent_resuming, R.string.local_agent_resumed),
        PHONE(
                "phone_status",
                PHONE_MS,
                R.string.local_agent_checking_phone,
                R.string.local_agent_phone_done),
        SEND("send", TASK_MS, R.string.local_agent_working, R.string.local_agent_done),
        STOP("stop", SHORT_MS, R.string.local_agent_stopping, R.string.local_agent_stopped);

        final String wire;
        final int timeout, running, finished;

        Op(String wire, int timeout, int running, int finished) {
            this.wire = wire;
            this.timeout = timeout;
            this.running = running;
            this.finished = finished;
        }

        /** Whether text can follow, so a status event doesn't end the response. */
        boolean streams() {
            return this == SEND || this == PHONE;
        }
    }

    /** The one session, kept across rotation. Main thread only. */
    private static final class Session {
        LocalAgentActivity screen;
        Call call, last;
        // Null until the runtime has said so.
        Boolean signedIn;
        boolean hasThread;
        int outcome;
        boolean partial, truncated, clearPrompt;
        Op replyFrom;
        final StringBuilder reply = new StringBuilder();

        boolean busy() {
            return call != null && !call.quiet;
        }

        void start(Op op, String text, boolean quiet) {
            if (call != null) {
                call.cancel();
                if (call.op.streams()) partial = true;
            }
            if (!quiet) outcome = 0;
            if (op == Op.NEW || op == Op.RESUME || op.streams()) {
                reply.setLength(0);
                partial = truncated = false;
                replyFrom = op;
            }
            call = launch(op, text, quiet);
            changed();
        }

        private Call launch(Op op, String text, boolean quiet) {
            // Runs after the previous call, so a late stop can't end a newer task.
            Call next = new Call(this, op, text, quiet, last);
            last = next;
            next.start();
            return next;
        }

        void onStatus(Call from, boolean signedIn, boolean hasThread) {
            if (from != call) return;
            this.signedIn = signedIn;
            this.hasThread = hasThread;
            changed();
        }

        void onText(Call from, String text) {
            if (from != call) return;
            int room = MAX_REPLY - reply.length();
            if (text.length() > room) truncated = true;
            for (int i = 0; i < text.length() && reply.length() < MAX_REPLY; i++) {
                char c = text.charAt(i);
                if (!hidden(c)) reply.append(c);
            }
            changed();
        }

        /** An error of 0 means the runtime confirmed the end. */
        void onEnd(Call from, int error, boolean sawStatus) {
            // Drops the last prompt from memory.
            if (from == last) last = null;
            if (from != call) return;
            call = null;
            if (error == R.string.local_agent_missing || error == R.string.local_agent_untrusted) {
                signedIn = null;
                hasThread = false;
            } else if (error == R.string.local_agent_error_signin) {
                signedIn = false;
            } else if (error == R.string.local_agent_error_thread) {
                hasThread = false;
            }
            if (error != 0) {
                outcome = error;
                if (from.op.streams()) partial = true;
            } else if (!from.quiet) {
                outcome = from.op.finished;
                if (from.op.streams() && reply.length() == 0) outcome = R.string.local_agent_empty;
                if (from.op == Op.SEND) clearPrompt = true;
                if (!sawStatus && from.op != Op.STATUS) {
                    start(Op.STATUS, null, true);
                    return;
                }
            }
            changed();
        }

        /** Ends any task without waiting for the answer, and forgets the session's text. */
        void halt() {
            if (call != null) call.cancel();
            launch(Op.STOP, null, true);
            forget();
        }

        /** Called when a screen goes away for good. */
        void close(LocalAgentActivity closing) {
            if (screen != closing) return;
            screen = null;
            // A stop that is already on its way finishes by itself.
            if (busy() && call.op != Op.STOP) {
                halt();
            } else {
                if (call != null && call.op != Op.STOP) call.cancel();
                forget();
            }
        }

        private void forget() {
            call = null;
            signedIn = null;
            hasThread = partial = truncated = clearPrompt = false;
            outcome = 0;
            replyFrom = null;
            reply.setLength(0);
        }

        void changed() {
            if (screen != null) screen.scheduleRender();
        }

        /** Characters that could disguise or reorder untrusted text. */
        private static boolean hidden(char c) {
            return (Character.isISOControl(c) && c != '\n' && c != '\t')
                    || c == 0x200E
                    || c == 0x200F
                    || (c >= 0x202A && c <= 0x202E)
                    || (c >= 0x2066 && c <= 0x2069);
        }
    }

    /** One connection with one request. Never touches views. */
    private static final class Call extends Thread {
        final Op op;
        final boolean quiet;
        private final Session session;
        private final String text;
        private final LocalSocket socket = new LocalSocket();
        private Call previous;
        // Guarded by this.
        private boolean cancelled, closed;
        private boolean sawStatus;

        Call(Session session, Op op, String text, boolean quiet, Call previous) {
            super("local-agent");
            this.session = session;
            this.op = op;
            this.text = text;
            this.quiet = quiet;
            this.previous = previous;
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
            int error;
            try {
                if (previous != null) previous.join(HANDOVER_MS);
                previous = null;
                error = exchange();
            } catch (InterruptedException | IOException | JSONException failure) {
                error =
                        op == Op.STOP
                                ? R.string.local_agent_error_stop
                                : R.string.local_agent_error_lost;
            } finally {
                close();
            }
            int result = error;
            MAIN.post(() -> session.onEnd(this, result, sawStatus));
        }

        private int exchange() throws IOException, JSONException {
            if (cancelled()) return R.string.local_agent_stopped;
            JSONObject request = new JSONObject().put("op", op.wire);
            if (text != null) request.put("text", text);
            // JSONObject escapes line breaks, so this is always one line.
            byte[] line = (request + "\n").getBytes(StandardCharsets.UTF_8);
            if (line.length > MAX_REQUEST) return R.string.local_agent_error_failed;
            try {
                socket.connect(
                        new LocalSocketAddress(SOCKET, LocalSocketAddress.Namespace.ABSTRACT));
            } catch (IOException unreachable) {
                return R.string.local_agent_missing;
            }
            // Any app can claim an abstract name, so check who is listening before sending.
            Credentials peer = socket.getPeerCredentials();
            if (peer == null || peer.getUid() != RUNTIME_UID) {
                return R.string.local_agent_untrusted;
            }
            socket.setSoTimeout(op.timeout);
            if (cancelled()) return R.string.local_agent_stopped;
            socket.getOutputStream().write(line);
            return receive(new BufferedInputStream(socket.getInputStream()));
        }

        private int receive(InputStream in) throws IOException, JSONException {
            int total = 0;
            ByteArrayOutputStream line = new ByteArrayOutputStream();
            while (true) {
                int next = in.read();
                if (next < 0) throw new IOException("closed early");
                if (++total > MAX_RESPONSE || line.size() > MAX_LINE) {
                    throw new IOException("too long");
                }
                if (next != '\n') {
                    line.write(next);
                    continue;
                }
                JSONObject event =
                        new JSONObject(new String(line.toByteArray(), StandardCharsets.UTF_8));
                line.reset();
                switch (event.getString("event")) {
                    case "status":
                        boolean signedIn = event.getBoolean("signedIn");
                        boolean hasThread = event.getBoolean("hasThread");
                        sawStatus = true;
                        MAIN.post(() -> session.onStatus(this, signedIn, hasThread));
                        if (!op.streams()) return 0;
                        break;
                    case "delta":
                        String part = event.getString("text");
                        if (op.streams()) MAIN.post(() -> session.onText(this, part));
                        break;
                    case "done":
                        // A status request must be answered with a status.
                        return op == Op.STATUS ? R.string.local_agent_error_failed : 0;
                    case "error":
                        return error(event.getString("code"));
                    default:
                        throw new IOException("unknown event");
                }
            }
        }

        private int error(String code) {
            switch (code) {
                case "offline":
                    return R.string.local_agent_offline;
                case "signed_out":
                    return R.string.local_agent_error_signin;
                case "no_thread":
                    return R.string.local_agent_error_thread;
                case "busy":
                    return R.string.local_agent_error_busy;
                case "tool":
                    return R.string.local_agent_error_tool;
                case "stopped":
                    return op == Op.STOP ? 0 : R.string.local_agent_stopped;
                default:
                    return op == Op.STOP
                            ? R.string.local_agent_error_stop
                            : R.string.local_agent_error_failed;
            }
        }
    }

    private static final Session SESSION = new Session();

    private final Runnable render = this::render;
    private final BroadcastReceiver ended =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    stopRuntime();
                }
            };

    private EditText prompt;
    private boolean resumed, registered;

    /**
     * Ends any task on the runtime and closes the screen if it is open. Works with agent mode off
     * and while locked, and is safe to repeat. Any thread.
     */
    static void stopRuntime() {
        MAIN.post(
                () -> {
                    LocalAgentActivity open = SESSION.screen;
                    SESSION.screen = null;
                    SESSION.halt();
                    if (open != null) open.finish();
                });
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        setRecentsScreenshotEnabled(false);
        if (!AgentMode.enabled(this)) {
            finish();
            return;
        }
        IntentFilter filter = new IntentFilter(AgentMode.ACTION_STOP);
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        registerReceiver(ended, filter, RECEIVER_NOT_EXPORTED);
        registered = true;
        setContentView(R.layout.local_agent);
        fitSystemBars();
        prompt = findViewById(R.id.local_agent_prompt);
        String draft = (String) getLastNonConfigurationInstance();
        if (draft != null) prompt.setText(draft);
        prompt.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int at, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int at, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable s) {
                        scheduleRender();
                    }
                });
        on(R.id.local_agent_new, () -> request(Op.NEW, null));
        on(R.id.local_agent_resume, () -> request(Op.RESUME, null));
        on(R.id.local_agent_phone, () -> request(Op.PHONE, null));
        on(R.id.local_agent_send, this::send);
        // Not limited by focus or covered touches, because stopping is always safe.
        findViewById(R.id.local_agent_stop).setOnClickListener(view -> stopTask());
        findViewById(R.id.local_agent_close).setOnClickListener(view -> finish());
        SESSION.screen = this;
        render();
    }

    @Override
    public Object onRetainNonConfigurationInstance() {
        return prompt == null ? null : prompt.getText().toString();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (isFinishing()) return;
        if (!AgentMode.enabled(this)) {
            finish();
            return;
        }
        resumed = true;
        // Sign-in may have changed while this was in the background.
        if (SESSION.call == null) SESSION.start(Op.STATUS, null, SESSION.signedIn != null);
        render();
    }

    @Override
    protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override
    public void finish() {
        SESSION.close(this);
        super.finish();
    }

    @Override
    protected void onDestroy() {
        MAIN.removeCallbacks(render);
        if (registered) unregisterReceiver(ended);
        if (!isChangingConfigurations()) SESSION.close(this);
        super.onDestroy();
    }

    private void request(Op op, String text) {
        if (!SESSION.busy()) SESSION.start(op, text, false);
    }

    private void send() {
        String text = prompt.getText().toString().trim();
        if (text.isEmpty() || text.length() > MAX_PROMPT) return;
        if (Boolean.TRUE.equals(SESSION.signedIn)) request(Op.SEND, text);
    }

    private void stopTask() {
        if (SESSION.call == null || SESSION.call.op != Op.STOP) SESSION.start(Op.STOP, null, false);
    }

    private void on(int id, Runnable action) {
        View button = findViewById(id);
        // filterTouchesWhenObscured doesn't cover a partly covered window.
        button.setOnTouchListener(
                (view, event) -> {
                    int covered =
                            MotionEvent.FLAG_WINDOW_IS_OBSCURED
                                    | MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED;
                    if ((event.getFlags() & covered) == 0) return false;
                    view.setPressed(false);
                    return true;
                });
        button.setOnClickListener(
                view -> {
                    if (resumed && hasWindowFocus() && AgentMode.enabled(this)) action.run();
                });
    }

    /** Joins updates that arrive close together. */
    private void scheduleRender() {
        if (!MAIN.hasCallbacks(render)) MAIN.postDelayed(render, RENDER_MS);
    }

    private void render() {
        if (prompt == null || SESSION.screen != this) return;
        boolean busy = SESSION.busy();
        if (SESSION.clearPrompt) {
            SESSION.clearPrompt = false;
            prompt.setText("");
        }
        boolean signedIn = Boolean.TRUE.equals(SESSION.signedIn);
        boolean hasReply = SESSION.reply.length() > 0;

        StringBuilder status = new StringBuilder();
        if (busy) {
            status.append(getString(SESSION.call.op.running));
        } else {
            if (SESSION.outcome != 0) status.append(getString(SESSION.outcome));
            // A failed connection already explains why nothing is known.
            if (SESSION.signedIn != null || SESSION.outcome == 0) {
                if (status.length() > 0) status.append('\n');
                status.append(getString(sessionText()));
            }
            if (hasReply && SESSION.partial) {
                status.append('\n').append(getString(R.string.local_agent_partial));
            }
        }
        if (SESSION.truncated) {
            status.append('\n').append(getString(R.string.local_agent_truncated));
        }
        text(R.id.local_agent_status, status);

        show(R.id.local_agent_reply_label, hasReply);
        show(R.id.local_agent_reply, hasReply);
        if (hasReply) {
            text(
                    R.id.local_agent_reply_label,
                    getString(
                            SESSION.replyFrom == Op.PHONE
                                    ? R.string.local_agent_phone_label
                                    : R.string.local_agent_reply_label));
        }
        text(R.id.local_agent_reply, SESSION.reply);

        enable(R.id.local_agent_new, !busy);
        enable(R.id.local_agent_resume, !busy);
        enable(R.id.local_agent_phone, !busy);
        enable(R.id.local_agent_prompt, !busy);
        enable(
                R.id.local_agent_send,
                !busy && signedIn && !prompt.getText().toString().trim().isEmpty());
        enable(R.id.local_agent_stop, !busy || SESSION.call.op != Op.STOP);
    }

    private static int sessionText() {
        if (SESSION.signedIn == null) return R.string.local_agent_unknown;
        if (!SESSION.signedIn) return R.string.local_agent_signed_out;
        return SESSION.hasThread ? R.string.local_agent_has_thread : R.string.local_agent_no_thread;
    }

    private void enable(int id, boolean enabled) {
        findViewById(id).setEnabled(enabled);
    }

    private void show(int id, boolean visible) {
        findViewById(id).setVisibility(visible ? View.VISIBLE : View.GONE);
    }

    /** Skips unchanged text, which a screen reader would announce again. */
    private void text(int id, CharSequence value) {
        TextView view = findViewById(id);
        String text = value.toString();
        if (!text.contentEquals(view.getText())) view.setText(text);
    }

    private void fitSystemBars() {
        getWindow().setDecorFitsSystemWindows(false);
        findViewById(R.id.local_agent_root)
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
}
