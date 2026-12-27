package org.jesusos.assistant;

import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.util.Base64;
import android.view.ContextThemeWrapper;
import android.view.Display;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.UUID;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One agent conversation shown over whatever app is open. It is a prompt, then a card with the
 * answer, and folds into a status bar chip. Its window is only as large as the card, never takes
 * focus unless the user writes, and is gone while the phone is locked, while Phone Use controls the
 * screen, and while Agents itself is open. Approvals are only ever answered in Agents.
 */
final class LiveReply implements PhoneUseWatch.Listener, LiveReplyPanel.Listener {
    static final int NOTIFICATION = 41;

    private static final String CHANNEL = "live";
    // A finished conversation is continued by the next question for this long.
    private static final long KEEP_MS = 10 * 60_000;

    // Phone Use accepts no more than this for one field.
    private static final int[] RETRY_MS = {1_000, 4_000, 10_000};
    private static final long RESTORE_MS = 6 * 60 * 60_000;
    private static final long COVERED_MS = 700;
    private static final int MAX_DRAFT = 2000;

    private enum Mode {
        /** Only the chip. */
        FOLDED,
        CARD,
        SHEET,
        COMPOSE
    }

    /** What a question is about. */
    private static final class Subject {
        final String label, name;
        final boolean photo;
        /** Names the empty text field that had focus, or null. Only Phone Use can read it. */
        final String field;
        Bitmap picture;

        Subject(String label, String name, String field, Bitmap picture, boolean photo) {
            this.label = label;
            this.name = name;
            this.field = field;
            this.picture = picture;
            this.photo = photo;
        }
    }

    private static LiveReply instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final PhoneUseWatch phone;
    private final LiveReplyVoice voice;
    private LiveReplyState state;
    private ReplyStream stream;
    private JSONObject request;
    private Subject subject;
    /** Where the first question was asked, and its text field. Drafts only go there. */
    private String source = "", sourceLabel = "";
    private String sourceField;
    private boolean drafted;
    private DraftPermit draft;
    /** The linked machine from the settings, or null. Only a new conversation can choose it. */
    private JSONObject peer;
    private boolean remote;
    private int note;
    private Mode mode = Mode.FOLDED, before = Mode.FOLDED;
    private boolean locked, chatOpen, listening;
    private String written = "";
    private long endedAt;
    /** Failed attempts to follow the current run again since its last snapshot. */
    private int lost;

    // The window. All null while it is not on screen.
    private Context window;
    private LiveReplyPanel panel;
    // What the body shows, and the view that gets the rest of a running answer.
    private Mode drawn;
    private int drawnTurns;
    private TextView growing;
    private WindowManager.LayoutParams params;
    private boolean serviceOn, typing;
    /** What Android was last told about this conversation. */
    private String told = "";

    static LiveReply get(Context context) {
        if (instance == null) instance = new LiveReply(context.getApplicationContext());
        return instance;
    }

    /** Whether Android lets this app draw its card over others. */
    static boolean available(Context context) {
        return Settings.canDrawOverlays(context);
    }

    private LiveReply(Context app) {
        this.app = app;
        phone = new PhoneUseWatch(app, this);
        voice = new LiveReplyVoice(app, this::heard);
        locked = locked();
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        app.registerReceiver(
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        onLock(Intent.ACTION_SCREEN_OFF.equals(intent.getAction()));
                    }
                },
                filter,
                Context.RECEIVER_NOT_EXPORTED);
        app.registerReceiver(
                new BroadcastReceiver() {
                    @Override
                    public void onReceive(Context context, Intent intent) {
                        // Phone access was turned off, which also stops running requests.
                        if (live()) stop();
                    }
                },
                new IntentFilter(AgentMode.ACTION_STOP),
                Context.RECEIVER_NOT_EXPORTED);
        ((Application) app).registerActivityLifecycleCallbacks(new Chat());
        app.registerComponentCallbacks(
                new ComponentCallbacks() {
                    @Override
                    public void onConfigurationChanged(Configuration config) {
                        rebuild();
                    }

                    @Override
                    public void onLowMemory() {}
                });
    }

    // Entry points

    /**
     * Opens the prompt over the current app. The picture may be null. The next question continues a
     * conversation that is still on screen or ended a moment ago, and otherwise starts a new one.
     * {@code field} is what {@link DraftPermit#remember} returned before this window appeared.
     */
    void compose(Bitmap picture, String label, String name, String field, boolean photo) {
        if (locked()) return;
        locked = false;
        dropPicture();
        subject = new Subject(label, name, field, photo ? picture : withoutCard(picture), photo);
        if (state != null && !live() && SystemClock.elapsedRealtime() - endedAt > KEEP_MS) forget();
        peer = state == null ? PeerSettings.selected(app) : null;
        remote = false;
        before = Mode.FOLDED;
        mode = Mode.COMPOSE;
        render();
    }

    /** Whether the picture can go along. Not every linked machine accepts one. */
    private boolean pictureAllowed() {
        return !remote || peer.optBoolean("attachments");
    }

    /** Android takes the picture with this card in it. It covers the bottom, so cut there. */
    private Bitmap withoutCard(Bitmap picture) {
        if (picture == null || panel == null) return picture;
        int[] at = new int[2];
        panel.getLocationOnScreen(at);
        int screen =
                window.getSystemService(WindowManager.class)
                        .getMaximumWindowMetrics()
                        .getBounds()
                        .height();
        int height = Math.round(picture.getHeight() * (at[1] / (float) screen));
        if (height < picture.getHeight() / 4 || height >= picture.getHeight()) return picture;
        Bitmap cut = Bitmap.createBitmap(picture, 0, 0, picture.getWidth(), height);
        if (cut != picture) picture.recycle();
        return cut;
    }

    /** Follows a run that was started in Agents, when the user leaves it. Shows only the chip. */
    void follow(String environment, String thread, String turn) {
        if (thread.isEmpty()) return;
        if (state != null && live() && thread.equals(state.threadId)) return;
        closeStream();
        state = new LiveReplyState(environment, thread);
        state.attached(turn);
        request = null;
        source = sourceLabel = "";
        sourceField = null;
        drafted = false;
        mode = Mode.FOLDED;
        attach();
    }

    /**
     * After an update, a restart or a crash. Follows the last run again, or gets the end of it, and
     * the user can go on in the same conversation. The question itself was never saved.
     */
    void restore() {
        if (state != null) return;
        SharedPreferences saved = saved();
        String thread = saved.getString("thread", "");
        long age = System.currentTimeMillis() - saved.getLong("at", 0);
        if (thread.isEmpty() || age < 0 || age > RESTORE_MS) return;
        state = new LiveReplyState(saved.getString("environment", ""), thread);
        state.local = saved.getBoolean("local", true);
        state.attached(saved.getString("turn", ""));
        state.messageId = saved.getString("message", "");
        attach();
    }

    private void attach() {
        try {
            stream = new ReplyStream(app, this::onSnapshot);
            JSONObject run =
                    new JSONObject()
                            .put("environmentId", state.environmentId)
                            .put("threadId", state.threadId);
            // The question names the run even if T3 hadn't given it a turn yet.
            if (!state.turnId.isEmpty()) run.put("turnId", state.turnId);
            if (!state.messageId.isEmpty()) run.put("messageId", state.messageId);
            stream.attach(run);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        changed();
    }

    // Asking

    private void send() {
        String text = written.trim();
        if (text.isEmpty() || state != null && !state.canReply()) return;
        listen(false);
        if (!pictureAllowed()) dropPicture();
        if (state == null) {
            state =
                    new LiveReplyState(
                            remote ? peer.optString("environmentId") : LiveReplyState.LOCAL, "");
            if (remote) state.machine = peer.optString("label");
        }
        peer = null;
        remote = false;
        LiveReplyState.Command command =
                new LiveReplyState.Command(
                        UUID.randomUUID().toString(), UUID.randomUUID().toString(), text);
        Subject about = subject;
        subject = null;
        written = "";
        note = 0;
        // Another question over the same app keeps the field the conversation began with.
        if (about != null && !about.name.isEmpty() && !about.name.equals(source)) {
            source = about.name;
            sourceLabel = about.label;
            sourceField = about.field;
            drafted = false;
        }
        state.sent(command);
        mode = Mode.CARD;
        changed();
        LiveReplyState asked = state;
        new Thread(
                        () -> {
                            JSONObject out = request(asked, command, about);
                            main.post(
                                    () -> {
                                        if (state != asked || !asked.running()) return;
                                        request = out;
                                        dispatch();
                                    });
                        },
                        "live-reply")
                .start();
    }

    private static JSONObject request(
            LiveReplyState state, LiveReplyState.Command command, Subject about) {
        try {
            JSONObject out =
                    new JSONObject()
                            .put("environmentId", state.environmentId)
                            .put("threadId", state.threadId)
                            .put("commandId", command.commandId)
                            .put("messageId", command.messageId)
                            .put("text", command.text);
            if (about == null) return out;
            JSONObject context =
                    new JSONObject().put("app", about.label).put("package", about.name);
            if (about.picture != null) {
                byte[] jpeg = AskActivity.jpeg(about.picture);
                about.picture.recycle();
                if (jpeg != null)
                    context.put("picture", Base64.encodeToString(jpeg, Base64.NO_WRAP));
            }
            return out.put("context", context);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void dispatch() {
        closeStream();
        stream = new ReplyStream(app, this::onSnapshot);
        stream.start(request);
    }

    private void offered() {
        if (state == null) return;
        switch (state.offer()) {
            case CONTINUE:
                // A tap is the only way on. It is a normal message in the same conversation.
                written = app.getString(R.string.live_continue_message);
                send();
                return;
            case OPEN_CHAT:
                openChat();
                return;
            case SIGN_IN:
                fold();
                start(new Intent(app, ProviderLoginActivity.class));
                return;
            case SEND_AGAIN:
                if (request == null) return;
                state.retry();
                changed();
                dispatch();
                return;
            default:
                if (canInsert()) insert();
        }
    }

    void stop() {
        if (draft != null) {
            draft.cancel();
            inserted(R.string.live_insert_stopped);
            return;
        }
        if (state == null || state.ended()) return;
        if (stream != null) stream.cancel();
        state.stop();
        endedAt = SystemClock.elapsedRealtime();
        changed();
    }

    // Putting the answer into the app it was asked over

    private boolean canInsert() {
        return state != null
                && state.phase == LiveReplyState.Phase.DONE
                && sourceField != null
                && !state.answer().isEmpty()
                && note != R.string.live_inserted
                && LiveReplyText.draft(state.answer()).length() <= MAX_DRAFT;
    }

    /** Only from a tap, after the user could read the text. Phone Use checks the field itself. */
    private void insert() {
        String text = LiveReplyText.draft(state.answer());
        DraftPermit permit = new DraftPermit(app, sourceField);
        draft = permit;
        changed();
        permit.prepare(
                source,
                ready -> {
                    if (draft != permit) return;
                    if (!"ready".equals(ready)) {
                        inserted(R.string.live_insert_refused);
                        return;
                    }
                    permit.apply(
                            text,
                            applied -> {
                                if (draft != permit) return;
                                inserted(
                                        "applied".equals(applied)
                                                ? R.string.live_inserted
                                                : R.string.live_insert_unclear);
                            });
                });
    }

    private void inserted(int result) {
        draft = null;
        note = result;
        if (result == R.string.live_inserted) drafted = true;
        mode = Mode.CARD;
        changed();
    }

    // Snapshots

    private void onSnapshot(JSONObject s) {
        if (state == null) return;
        boolean was = state.live();
        if (lost(s)) return;
        if (!state.apply(
                s.optLong("seq"),
                s.optString("environmentId"),
                s.optString("threadId"),
                s.optString("turnId"),
                s.optString("state"),
                s.optString("text"),
                s.optBoolean("truncated"),
                s.optString("reason"),
                s.optString("kind"),
                s.has("accepted") && !s.optBoolean("accepted", true))) return;
        if (!s.optString("title").isEmpty()) state.title = s.optString("title");
        if (!s.optString("environment").isEmpty()) state.machine = s.optString("environment");
        if (was && !state.live()) endedAt = SystemClock.elapsedRealtime();
        if (state.editable()) {
            written = state.question();
            before = Mode.CARD;
        }
        changed();
    }

    /**
     * The connection to the phone's T3 service can end before the run does, for example when the
     * service restarts. That looks like a failure, so look at the run again before saying so. This
     * only watches. It never sends the question again.
     */
    private boolean lost(JSONObject s) {
        if (!"failed".equals(s.optString("state"))) {
            lost = 0;
            return false;
        }
        if (!"other".equals(s.optString("reason"))
                || s.has("accepted")
                || !state.live()
                || state.threadId.isEmpty()
                || lost >= RETRY_MS.length) return false;
        LiveReplyState watched = state;
        ReplyStream ended = stream;
        state.reconnect();
        main.postDelayed(
                () -> {
                    if (state == watched && stream == ended && state.live()) attach();
                },
                RETRY_MS[lost++]);
        changed();
        return true;
    }

    // Phone Use

    @Override
    public void onPhoneUse(boolean active, String ended) {
        if (!active && "stopped".equals(ended) && state != null) {
            // Stop on the Phone Use bar ends the whole request.
            if (stream != null && state.live()) stream.cancel();
            state.stop();
        }
        if (!active && mode == Mode.FOLDED && state != null && !state.running()) mode = Mode.CARD;
        changed();
        if (!active && panel != null) phone.shown();
    }

    // What the user does with the card

    void show() {
        if (state == null) return;
        mode = Mode.CARD;
        changed();
    }

    private void fold() {
        listen(false);
        mode = Mode.FOLDED;
        if (state == null) dropPicture();
        changed();
    }

    void dismiss() {
        listen(false);
        if (draft != null) draft.cancel();
        draft = null;
        closeStream();
        forget();
        dropPicture();
        written = "";
        mode = Mode.FOLDED;
        changed();
    }

    void openChat() {
        if (state == null) return;
        ReplyStream opener = stream;
        if (opener == null) return;
        opener.openChat(app);
        if (state.live()) fold();
        else dismiss();
    }

    @Override
    public void onDragUp() {
        if (mode == Mode.CARD) {
            mode = Mode.SHEET;
            render();
        }
    }

    @Override
    public void onDragDown() {
        if (mode == Mode.SHEET) {
            mode = Mode.CARD;
            render();
        } else if (mode == Mode.COMPOSE) {
            onBack();
        } else {
            fold();
        }
    }

    @Override
    public boolean onBack() {
        if (mode != Mode.COMPOSE) return false;
        listen(false);
        dropPicture();
        subject = null;
        mode = state == null ? Mode.FOLDED : before;
        render();
        return true;
    }

    private void write() {
        before = mode;
        mode = Mode.COMPOSE;
        render();
    }

    // Speech

    private void listen(boolean on) {
        if (listening == on) return;
        listening = on;
        if (on) voice.start();
        else voice.stop();
        if (panel != null) render();
    }

    private void heard(String text, boolean last) {
        if (!listening) return;
        if (text == null) {
            listening = false;
            note = R.string.live_not_heard;
        } else {
            written = text;
            if (panel != null) {
                EditText field = panel.findViewById(R.id.live_text);
                field.setText(text);
                field.setSelection(field.length());
            }
            if (last) listening = false;
        }
        render();
    }

    // State shared with the service and the status bar

    boolean live() {
        return state != null && state.live() || draft != null;
    }

    private void changed() {
        render();
        // Text arrives up to ten times a second. Only the card needs to know about that.
        String now =
                state == null
                        ? "" + (draft != null)
                        : String.join(
                                " ",
                                state.environmentId,
                                state.threadId,
                                state.turnId,
                                state.messageId,
                                "" + state.phase,
                                state.reason,
                                "" + state.reconnecting,
                                "" + state.seen,
                                "" + (draft != null));
        if (now.equals(told)) return;
        told = now;
        // A new conversation has nothing to return to until T3 has named it.
        if (state != null && !state.threadId.isEmpty()) {
            saved().edit()
                    .putLong("at", System.currentTimeMillis())
                    .putString("environment", state.environmentId)
                    .putBoolean("local", state.local)
                    .putString("thread", state.threadId)
                    .putString("turn", state.turnId)
                    .putString("message", state.messageId)
                    .apply();
        } else {
            saved().edit().clear().apply();
        }
        phone.watch(live());
        NotificationManager notes = app.getSystemService(NotificationManager.class);
        if (live() && !serviceOn) {
            serviceOn = true;
            try {
                app.startForegroundService(new Intent(app, ReplyService.class));
            } catch (RuntimeException refused) {
                // The reply still arrives while this app runs. Only its protection is missing.
                serviceOn = false;
            }
        }
        if (state == null && draft == null) {
            notes.cancel(NOTIFICATION);
            if (serviceOn) app.stopService(new Intent(app, ReplyService.class));
            serviceOn = false;
        } else {
            channel(notes);
            notes.notify(NOTIFICATION, notification());
            if (!live() && serviceOn) {
                // Starting it again lets it settle itself and leave the notification behind.
                app.startService(new Intent(app, ReplyService.class).setAction("settle"));
            }
        }
    }

    /** Called by the service. Leaves the foreground once there is nothing left to wait for. */
    void settle(ReplyService service) {
        if (live()) return;
        serviceOn = false;
        service.stopForeground(
                state == null
                        ? android.app.Service.STOP_FOREGROUND_REMOVE
                        : android.app.Service.STOP_FOREGROUND_DETACH);
        service.stopSelf();
    }

    private void channel(NotificationManager notes) {
        if (notes.getNotificationChannel(CHANNEL) != null) return;
        NotificationChannel channel =
                new NotificationChannel(
                        CHANNEL,
                        app.getString(R.string.live_channel),
                        NotificationManager.IMPORTANCE_LOW);
        channel.setShowBadge(false);
        notes.createNotificationChannel(channel);
    }

    Notification notification() {
        channel(app.getSystemService(NotificationManager.class));
        int line = R.string.live_working;
        int chip = 0;
        if (state != null && draft == null) {
            switch (state.phase) {
                case WAITING:
                    line = R.string.live_waiting_long;
                    chip = R.string.live_your_turn;
                    break;
                case DONE:
                    line = R.string.live_ready_long;
                    chip = state.seen ? 0 : R.string.live_ready;
                    break;
                case STOPPED:
                    line = R.string.live_stopped;
                    break;
                case FAILED:
                    line = R.string.live_failed_long;
                    chip = state.seen ? 0 : R.string.live_ready;
                    break;
                case SENDING:
                    line = R.string.live_sending;
                    break;
                default:
                    if (state.reconnecting) line = R.string.live_reconnecting;
            }
        }
        // Never any reply text, so nothing private reaches the lock screen or other listeners.
        Notification.Builder out =
                new Notification.Builder(app, CHANNEL)
                        .setSmallIcon(R.drawable.live_mark)
                        .setContentTitle(app.getString(R.string.live_title))
                        .setContentText(app.getString(line))
                        .setContentIntent(action(ReplyService.SHOW, 1))
                        .setDeleteIntent(action(ReplyService.DISMISS, 2))
                        .setVisibility(Notification.VISIBILITY_PRIVATE)
                        .setCategory(Notification.CATEGORY_STATUS)
                        .setOnlyAlertOnce(true)
                        .setOngoing(true)
                        .setLocalOnly(true)
                        .setShowWhen(false)
                        .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                        .setRequestPromotedOngoing(true);
        if (chip != 0) out.setShortCriticalText(app.getString(chip));
        if (live()) out.addAction(button(R.string.live_stop, ReplyService.STOP, 3));
        else out.addAction(button(R.string.live_dismiss, ReplyService.DISMISS, 2));
        out.addAction(button(R.string.live_open_chat, ReplyService.CHAT, 4));
        return out.build();
    }

    private Notification.Action button(int label, String action, int code) {
        return new Notification.Action.Builder(null, app.getString(label), action(action, code))
                .build();
    }

    private PendingIntent action(String action, int code) {
        return PendingIntent.getForegroundService(
                app,
                code,
                ReplyService.action(app, action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private SharedPreferences saved() {
        return app.getSharedPreferences("live", Context.MODE_PRIVATE);
    }

    private void forget() {
        state = null;
        request = null;
        source = sourceLabel = "";
        sourceField = null;
        drafted = false;
        note = 0;
    }

    private void closeStream() {
        if (stream != null) stream.close();
        stream = null;
    }

    private void dropPicture() {
        if (subject != null && subject.picture != null) {
            subject.picture.recycle();
            subject.picture = null;
        }
    }

    private void start(Intent intent) {
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private boolean locked() {
        return app.getSystemService(KeyguardManager.class).isKeyguardLocked()
                || !app.getSystemService(PowerManager.class).isInteractive();
    }

    private void onLock(boolean off) {
        locked = off || locked();
        if (locked) {
            listen(false);
            dropPicture();
            subject = null;
            // It waits in the status bar, and never opens by itself over what comes next.
            if (mode != Mode.FOLDED) mode = Mode.FOLDED;
        }
        render();
    }

    /** Whether Agents is on screen. It shows the same conversation better than a card would. */
    private final class Chat implements Application.ActivityLifecycleCallbacks {
        private void seen(Activity activity, boolean open) {
            if (!(activity instanceof T3Activity) || chatOpen == open) return;
            chatOpen = open;
            if (open && mode != Mode.FOLDED) mode = Mode.FOLDED;
            render();
        }

        @Override
        public void onActivityStarted(Activity activity) {
            seen(activity, true);
        }

        @Override
        public void onActivityStopped(Activity activity) {
            seen(activity, false);
        }

        @Override
        public void onActivityCreated(Activity activity, Bundle state) {}

        @Override
        public void onActivityResumed(Activity activity) {}

        @Override
        public void onActivityPaused(Activity activity) {}

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle state) {}

        @Override
        public void onActivityDestroyed(Activity activity) {}
    }

    // Window

    private boolean wanted() {
        return mode != Mode.FOLDED
                && !locked
                && !chatOpen
                && draft == null
                && !phone.active()
                && (state != null || mode == Mode.COMPOSE);
    }

    private void render() {
        if (!wanted()) {
            remove();
            return;
        }
        if (panel == null) {
            if (!add()) return;
            if (mode == Mode.COMPOSE) main.postDelayed(new Covered(panel), COVERED_MS);
        }
        if (state != null && !state.running()) state.seen = true;
        draw();
    }

    /**
     * A few system screens, such as permission dialogs and the contact editor, make Android hide
     * every overlay, and it doesn't tell this app. The prompt then never gets focus. What the user
     * types would go to the screen behind it, so open Agents instead.
     */
    private final class Covered implements Runnable {
        private final LiveReplyPanel prompt;

        Covered(LiveReplyPanel prompt) {
            this.prompt = prompt;
        }

        @Override
        public void run() {
            if (panel != prompt || mode != Mode.COMPOSE || panel.hasWindowFocus()) return;
            if (state == null) dismiss();
            else fold();
            start(new Intent(app, T3Activity.class));
        }
    }

    private void rebuild() {
        if (panel == null) return;
        remove();
        render();
    }

    private boolean add() {
        Display display =
                app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        window =
                new ContextThemeWrapper(
                        app.createDisplayContext(display)
                                .createWindowContext(
                                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null),
                        R.style.JosTheme);
        FrameHost host = new FrameHost(window);
        panel =
                (LiveReplyPanel)
                        LayoutInflater.from(window).inflate(R.layout.live_reply, host, false);
        host.addView(panel);
        panel.listen(this);
        if (window.getResources().getConfiguration().fontScale > 1.15f) {
            // Two labels don't fit beside each other in large text.
            View offer = panel.findViewById(R.id.live_offer);
            ViewGroup row = (ViewGroup) offer.getParent();
            row.removeView(offer);
            LinearLayout.LayoutParams wide =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
            wide.setMargins(dp(16), dp(8), dp(16), dp(4));
            panel.addView(offer, panel.indexOfChild(row), wide);
        }
        params =
                new WindowManager.LayoutParams(
                        WindowManager.LayoutParams.MATCH_PARENT,
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        flags(),
                        PixelFormat.TRANSLUCENT);
        params.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        params.setTitle("Agents reply");
        params.windowAnimations = android.R.style.Animation_InputMethod;
        params.softInputMode =
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
                        | (mode == Mode.COMPOSE
                                ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                                : 0);
        wire();
        place();
        try {
            window.getSystemService(WindowManager.class).addView(host, params);
            return true;
        } catch (RuntimeException refused) {
            // The user turned "display over other apps" off. The notification still works.
            panel = null;
            window = null;
            params = null;
            return false;
        }
    }

    private int flags() {
        int flags =
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        // Both flags together leave the keyboard to the app, but above this window. With only the
        // first one, the card would cover the keys the user is typing on.
        return mode == Mode.COMPOSE
                ? flags
                : flags
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
    }

    private void remove() {
        if (panel == null) return;
        LiveReplyPanel old = panel;
        View host = (View) old.getParent();
        panel = null;
        drawn = null;
        growing = null;
        typing = false;
        old.listen(null);
        window.getSystemService(WindowManager.class).removeViewImmediate(host);
        window = null;
        params = null;
    }

    private int dp(float value) {
        return Math.round(value * window.getResources().getDisplayMetrics().density);
    }

    /** Above the navigation area, and above the keyboard, whoever opened it. */
    private void place() {
        Rect screen =
                window.getSystemService(WindowManager.class).getMaximumWindowMetrics().getBounds();
        params.width = Math.min(screen.width() - dp(16), dp(480));
        params.setFitInsetsTypes(
                WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.ime());
        params.y = dp(8);
        float share = mode == Mode.SHEET ? .62f : screen.width() > screen.height() ? .6f : .4f;
        // The user is typing in the app. Leave its text field visible.
        if (typing && mode == Mode.CARD) share = note == 0 ? .22f : .3f;
        panel.limit(Math.round(screen.height() * share), mode == Mode.SHEET);
    }

    /** Lets the card slide inside its own window, which is never larger than the card. */
    private final class FrameHost extends android.widget.FrameLayout {
        FrameHost(Context context) {
            super(context);
        }

        @Override
        public WindowInsets onApplyWindowInsets(WindowInsets insets) {
            boolean open = insets.isVisible(WindowInsets.Type.ime());
            if (open != typing) {
                typing = open;
                post(LiveReply.this::render);
            }
            return super.onApplyWindowInsets(insets);
        }

        /** The keyboard only opens for a focused window, once it is connected to the field. */
        @Override
        public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (focused) post(LiveReply.this::keyboard);
        }
    }

    private void keyboard() {
        if (panel == null || mode != Mode.COMPOSE) return;
        EditText field = panel.findViewById(R.id.live_text);
        field.requestFocus();
        app.getSystemService(InputMethodManager.class).showSoftInput(field, 0);
    }

    private void wire() {
        on(R.id.live_reply, v -> write());
        on(R.id.live_offer, v -> offered());
        on(R.id.live_stop, v -> stop());
        on(R.id.live_chat, v -> openChat());
        on(R.id.live_header_chat, v -> openChat());
        on(R.id.live_close, v -> dismiss());
        // Closing never abandons a run. It goes on behind the mark in the status bar.
        on(
                R.id.live_header_close,
                v -> {
                    if (live()) fold();
                    else dismiss();
                });
        on(R.id.live_more, v -> onDragUp());
        on(R.id.live_send, v -> send());
        on(
                R.id.live_machine,
                v -> {
                    remote = !remote;
                    draw();
                });
        on(R.id.live_mic, v -> listen(!listening));
        on(
                R.id.live_picture_remove,
                v -> {
                    dropPicture();
                    draw();
                });
        EditText field = panel.findViewById(R.id.live_text);
        field.setText(written);
        field.setSelection(field.length());
        field.addTextChangedListener(
                new TextWatcher() {
                    @Override
                    public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        written = text.toString();
                        if (panel != null)
                            panel.findViewById(R.id.live_send)
                                    .setEnabled(!written.trim().isEmpty());
                    }
                });
        field.setOnEditorActionListener(
                (v, action, event) -> {
                    boolean enter =
                            event != null
                                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                                    && event.getAction() == KeyEvent.ACTION_DOWN
                                    && !event.isShiftPressed();
                    if (action != EditorInfo.IME_ACTION_SEND && !enter) return false;
                    send();
                    return true;
                });
        panel.findViewById(R.id.live_scroll).setOnTouchListener(this::scrollTouch);
        actions();
    }

    /** The short card doesn't scroll. A drag there opens or folds it. */
    private boolean scrollTouch(View view, MotionEvent event) {
        return mode != Mode.SHEET;
    }

    private void actions() {
        panel.setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            View host, android.view.accessibility.AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        if (mode == Mode.CARD) add(info, R.id.live_expand, R.string.live_expand);
                        if (mode == Mode.SHEET)
                            add(info, R.id.live_collapse, R.string.live_collapse);
                        if (mode != Mode.COMPOSE) add(info, R.id.live_fold, R.string.live_fold);
                    }

                    private void add(
                            android.view.accessibility.AccessibilityNodeInfo info,
                            int id,
                            int label) {
                        info.addAction(
                                new android.view.accessibility.AccessibilityNodeInfo
                                        .AccessibilityAction(id, app.getString(label)));
                    }

                    @Override
                    public boolean performAccessibilityAction(View host, int action, Bundle args) {
                        if (action == R.id.live_expand) onDragUp();
                        else if (action == R.id.live_collapse) onDragDown();
                        else if (action == R.id.live_fold) fold();
                        else return super.performAccessibilityAction(host, action, args);
                        return true;
                    }
                });
    }

    private void on(int id, View.OnClickListener listener) {
        panel.findViewById(id).setOnClickListener(listener);
    }

    private void visible(int id, boolean on) {
        panel.findViewById(id).setVisibility(on ? View.VISIBLE : View.GONE);
    }

    // Contents

    private void draw() {
        boolean compose = mode == Mode.COMPOSE, sheet = mode == Mode.SHEET;
        params.flags = flags();
        place();
        window.getSystemService(WindowManager.class)
                .updateViewLayout((View) panel.getParent(), params);
        panel.setAccessibilityPaneTitle(
                app.getString(compose && state == null ? R.string.live_pane_ask : R.string.live_pane));

        visible(R.id.live_header, sheet);
        if (sheet) {
            String machine =
                    state.local || state.machine.isEmpty()
                            ? app.getString(R.string.live_on_phone)
                            : state.machine;
            // T3 names a thread only after its first answer.
            boolean named = !state.title.isEmpty() && !state.title.equals("New thread");
            text(R.id.live_name, named ? state.title + " · " + machine : machine);
        }
        body(sheet, compose);

        LiveReplyState.Offer offer =
                state == null ? LiveReplyState.Offer.NONE : state.offer();
        boolean waiting = offer == LiveReplyState.Offer.CONTINUE
                || offer == LiveReplyState.Offer.OPEN_CHAT;
        panel.setActivated(waiting && !compose);
        status(compose);

        visible(R.id.live_actions, !compose);
        boolean running = state != null && state.running();
        visible(R.id.live_stop, running);
        visible(R.id.live_chat, !sheet);
        visible(R.id.live_close, !sheet && !running);
        View reply = panel.findViewById(R.id.live_reply);
        // While it works there is nothing to reply to yet, but the row keeps its shape.
        reply.setVisibility(state != null && state.canReply() ? View.VISIBLE : View.INVISIBLE);
        int label = label(offer);
        visible(R.id.live_offer, label != 0 && !compose);
        if (label != 0) text(R.id.live_offer, app.getString(label));

        visible(R.id.live_compose, compose);
        boolean picture = compose && subject != null && subject.picture != null;
        visible(R.id.live_picture_row, picture);
        ImageView shown = panel.findViewById(R.id.live_picture);
        shown.setImageBitmap(picture ? subject.picture : null);
        shown.setAlpha(pictureAllowed() ? 1 : .4f);
        if (picture) {
            shown.setContentDescription(app.getString(R.string.live_picture, subject.label));
            text(
                    R.id.live_picture_note,
                    !pictureAllowed()
                            ? app.getString(R.string.live_picture_stays, peer.optString("label"))
                            : app.getString(
                                    subject.photo
                                            ? R.string.live_photo_note
                                            : R.string.live_picture_note));
        }
        visible(R.id.live_machine, compose && peer != null);
        if (peer != null) {
            String project = peer.optString("project");
            String name = peer.optString("label");
            text(
                    R.id.live_machine,
                    !remote
                            ? app.getString(R.string.live_on_phone)
                            : project.isEmpty() ? name : name + " · " + project);
        }
        if (!compose) return;
        visible(R.id.live_mic, voice.available());
        panel.findViewById(R.id.live_mic).setActivated(listening);
        EditText field = panel.findViewById(R.id.live_text);
        field.setHint(state == null ? R.string.live_ask_hint : R.string.live_reply);
        if (!field.getText().toString().equals(written)) field.setText(written);
        panel.findViewById(R.id.live_send).setEnabled(!written.trim().isEmpty());
        if (panel.hasWindowFocus()) keyboard();
        else field.requestFocus();
    }

    private int label(LiveReplyState.Offer offer) {
        switch (offer) {
            case CONTINUE:
                return R.string.live_continue;
            case OPEN_CHAT:
                return R.string.live_open_chat;
            case SIGN_IN:
                return R.string.live_sign_in;
            case SEND_AGAIN:
                return R.string.live_send_again;
            default:
                if (!canInsert()) return 0;
                return drafted ? R.string.live_insert_again : R.string.live_insert;
        }
    }

    private void status(boolean compose) {
        int line = 0;
        if (compose) {
            if (listening) line = R.string.live_listening;
        } else if (state.reconnecting) {
            line = R.string.live_reconnecting;
        } else if (state.phase == LiveReplyState.Phase.SENDING) {
            line = R.string.live_sending;
        } else if (state.phase == LiveReplyState.Phase.WORKING && state.answer().isEmpty()) {
            line = R.string.live_working;
        }
        String said = line == 0 ? "" : app.getString(line);
        if (line == 0 && note != 0) {
            said =
                    app.getString(note, sourceLabel);
        }
        visible(R.id.live_status, !said.isEmpty());
        TextView view = panel.findViewById(R.id.live_status);
        if (!said.contentEquals(view.getText())) view.setText(said);
        Drawable mark = line == 0 ? null : app.getDrawable(R.drawable.live_mark).mutate();
        if (mark != null) {
            mark.setTint(window.getColor(R.color.jos_accent));
            mark.setBounds(0, 0, dp(16), dp(16));
        }
        view.setCompoundDrawablesRelative(mark, null, null, null);
    }

    /** What to say in place of an answer, or 0. */
    private int problem() {
        switch (state.phase) {
            case WAITING:
                return "approval".equals(state.kind)
                        ? R.string.live_approval
                        : state.answer().isEmpty() ? R.string.live_waiting : 0;
            case STOPPED:
                return R.string.live_stopped;
            case DONE:
                return state.answer().isEmpty() ? R.string.live_no_text : 0;
            case FAILED:
                if ("signed_out".equals(state.reason)) return R.string.live_signed_out;
                if ("limit".equals(state.reason)) return R.string.live_limit;
                if (state.editable()) return R.string.live_refused;
                if (!state.answer().isEmpty()) return R.string.live_broken;
                return "offline".equals(state.reason)
                        ? R.string.live_offline
                        : R.string.live_not_confirmed;
            default:
                return 0;
        }
    }

    private void body(boolean sheet, boolean compose) {
        LinearLayout body = panel.findViewById(R.id.live_body);
        ScrollView scroll = panel.findViewById(R.id.live_scroll);
        // Once the text is in the app, only the confirmation is left to say.
        boolean empty =
                state == null
                        || compose && state.answer().isEmpty()
                        || mode == Mode.CARD && note == R.string.live_inserted;
        // Growing text keeps its view, so a reader or screen reader doesn't lose its place.
        if (!empty
                && growing != null
                && drawn == mode
                && drawnTurns == state.turns.size()
                && state.running()
                && !state.answer().isEmpty()) {
            boolean atEnd = !sheet || !scroll.canScrollVertically(1);
            growing.setText(styled(state.answer()));
            if (atEnd) follow(scroll);
            return;
        }
        drawn = mode;
        growing = null;
        drawnTurns = state == null ? 0 : state.turns.size();
        body.removeAllViews();
        visible(R.id.live_more, false);
        scroll.setVisibility(empty ? View.GONE : View.VISIBLE);
        scroll.setVerticalScrollBarEnabled(sheet);
        if (empty) return;
        if (sheet) {
            for (LiveReplyState.Turn turn : state.turns) {
                if (!turn.question.isEmpty()) {
                    TextView asked = prose(turn.question);
                    asked.setBackgroundResource(R.drawable.jos_field);
                    asked.setPadding(dp(12), dp(8), dp(12), dp(8));
                    LinearLayout.LayoutParams right =
                            new LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.WRAP_CONTENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT);
                    right.gravity = Gravity.END;
                    right.setMargins(dp(40), dp(8), 0, dp(12));
                    body.addView(asked, right);
                }
                if (turn.answer.isEmpty()) continue;
                growing = prose(styled(turn.answer));
                body.addView(growing);
            }
            if (state.answer().isEmpty()) growing = null;
        } else if (!state.answer().isEmpty()) {
            TextView answer = prose(styled(state.answer()));
            if (compose) {
                answer.setMaxLines(2);
                answer.setEllipsize(android.text.TextUtils.TruncateAt.END);
                answer.setTextColor(window.getColor(R.color.jos_text_muted));
            }
            body.addView(answer);
            if (!compose && state.running()) growing = answer;
            else if (!compose) panel.post(() -> more(answer));
        }
        int problem = compose ? 0 : problem();
        if (problem != 0) {
            TextView said = prose(app.getString(problem));
            if (body.getChildCount() > 0) said.setPadding(0, dp(8), 0, 0);
            said.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            body.addView(said);
        }
        scroll.setVisibility(body.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        // A running answer shows its newest lines. A finished one is read from the start.
        if (sheet || growing != null) follow(scroll);
        else scroll.scrollTo(0, 0);
    }

    /** Moves to the end, once the new text has been laid out. */
    private void follow(ScrollView scroll) {
        scroll.post(
                () -> {
                    View body = scroll.getChildAt(0);
                    scroll.scrollTo(0, Math.max(0, body.getHeight() - scroll.getHeight()));
                });
    }

    /** Says how much of a long answer is below the card's edge. */
    private void more(TextView answer) {
        if (panel == null || mode != Mode.CARD || answer.getParent() == null) return;
        View scroll = panel.findViewById(R.id.live_scroll);
        Layout layout = answer.getLayout();
        if (layout == null || scroll.getHeight() == 0) return;
        int bottom = scroll.getHeight() - ((View) answer.getParent()).getPaddingTop();
        int hidden = 0;
        for (int i = layout.getLineCount() - 1; i >= 0 && layout.getLineBottom(i) > bottom; i--)
            hidden++;
        TextView more = panel.findViewById(R.id.live_more);
        if (hidden == 0) return;
        if (more.getVisibility() != View.VISIBLE) {
            more.setVisibility(View.VISIBLE);
            // The button takes room from the text, so count again with it in place.
            panel.post(() -> more(answer));
        }
        String said =
                window.getResources().getQuantityString(R.plurals.live_more, hidden, hidden);
        if (!said.contentEquals(more.getText())) more.setText(said);
    }

    private void text(int id, CharSequence value) {
        TextView view = panel.findViewById(id);
        if (!value.toString().contentEquals(view.getText())) view.setText(value);
    }

    private TextView prose(CharSequence value) {
        TextView view = new TextView(window, null, 0, R.style.JosText_Prose);
        view.setText(value);
        view.setLayoutParams(
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    private Spannable styled(String markdown) {
        LiveReplyText parsed = LiveReplyText.of(markdown);
        SpannableString out = new SpannableString(parsed.text);
        for (LiveReplyText.Range range : parsed.ranges) {
            Object span;
            switch (range.style) {
                case BOLD:
                case HEADING:
                    span = new StyleSpan(Typeface.BOLD);
                    break;
                case ITALIC:
                    span = new StyleSpan(Typeface.ITALIC);
                    break;
                case CODE:
                    span = new TypefaceSpan("monospace");
                    break;
                default:
                    span = new ForegroundColorSpan(window.getColor(R.color.jos_accent));
            }
            out.setSpan(span, range.start, range.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return out;
    }
}
