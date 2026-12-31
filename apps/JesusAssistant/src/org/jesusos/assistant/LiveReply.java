package org.jesusos.assistant;

import android.app.Activity;
import android.app.Application;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.hardware.display.DisplayManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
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
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.jesusos.assistant.LiveReplySource.Edit;
import org.jesusos.assistant.LiveReplySource.Subject;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * One agent conversation shown over whatever app is open. It is a prompt, then a card with the
 * answer. {@link LiveReplySteps} says how it opens, shrinks to a tab and folds into a status bar
 * chip. The small card is only as large as its text and never takes focus by itself. It is gone
 * while the phone is locked, while Phone Use controls the screen, and while Agents itself is open.
 * Approvals are only ever answered in Agents.
 */
final class LiveReply
        implements PhoneUseWatch.Listener, LiveReplyPanel.Listener, LiveReplyTab.Listener {
    static final int NOTIFICATION = 41;

    private static final String CHANNEL = "live";
    // A finished conversation is continued by the next question for this long.
    private static final long KEEP_MS = 10 * 60_000;

    private static final int[] RETRY_MS = {1_000, 4_000, 10_000};
    private static final long RESTORE_MS = 6 * 60 * 60_000;
    // After the first frame, or at the latest without one.
    private static final long COVERED_MS = 1000;
    private static final long UNDRAWN_MS = 5000;
    private static final long STOP_MS = 20_000;
    private static final int MAX_NAME = 80;
    // A second tap this soon was meant for the button that has just moved away.
    private static final long QUIET_MS = ViewConfiguration.getDoubleTapTimeout();

    /** How the body is laid out. */
    private enum Look {
        /** The last answer, as much as fits. */
        SMALL,
        /** Its first lines, above the message field. */
        PREVIEW,
        /** Every question and answer. */
        FULL
    }

    private static LiveReply instance;

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final PhoneUseWatch phone;
    private final LiveReplyVoice voice;
    private final LiveReplySteps steps = new LiveReplySteps();
    private final LiveReplyTab tab;
    private LiveReplyState state;
    private ReplyStream stream;
    private JSONObject request;

    /** What the last question was about. Its picture is in the request. */
    private Subject<Bitmap> sentAbout;

    private Subject<Bitmap> subject;

    /** Where the last question with a subject was asked. Drafts only go there. */
    private LiveReplySource source = LiveReplySource.NONE;

    /** The field that already holds an answer from this card, or null. */
    private String inserted;

    // Unlike the last inserted field, this action belongs only to the current answer.
    private Edit edit = Edit.CLOSED;
    private DraftPermit draft;
    private Covered covered;
    private ReplySheetActivity sheet;

    /** The linked machine from the settings, or null. Only a new conversation can choose it. */
    private JSONObject peer;

    private boolean remote;
    private int note;

    /** Whether the prompt has just opened and still needs the keyboard. */
    private boolean opening;

    private boolean locked, listening;

    /** This app's own screens that are open. A card over them would block their buttons. */
    private final Set<Activity> screens = new HashSet<>();

    private String written = "";

    /** What was written before the user started to speak. */
    private String spokenAfter = "";

    /** Whether Close has asked about unsent text, so that the next tap discards it. */
    private boolean closing;

    /** When the card last changed its shape for a tap. */
    private long movedAt = -QUIET_MS;

    /** Whether the user had seen the end of a restored run. */
    private boolean read;

    private long endedAt;

    /** Failed attempts to follow the current run again since its last snapshot. */
    private int lost;

    // The window. All null while it is not on screen.
    private Context window;
    private LiveReplyPanel panel;
    // What the body shows, and the view that gets the rest of a running answer.
    private Look drawn;
    private int drawnTurns;
    private TextView growing;
    private WindowManager.LayoutParams params;
    // The whole conversation as T3 draws it, once the user has opened it.
    private LiveReplyPage page;
    private boolean serviceOn, typing;

    /** The service, while Android runs it. */
    private ReplyService service;

    private final Runnable unconfirmed = this::stopLost;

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
        tab = new LiveReplyTab(app, this);
        locked = locked();
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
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
                        // Revocation invalidates the editor even when no request is running.
                        invalidateDraft();
                        if (live()) stop();
                        else changed();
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
     * {@code field} is what {@link DraftPermit#inspect} returned before this window appeared.
     */
    void compose(Bitmap picture, String label, String name, String field, boolean photo) {
        compose(picture, new LiveReplySource(name, label, field), photo);
    }

    void compose(Bitmap picture, LiveReplySource editor, boolean photo) {
        if (locked()) {
            if (picture != null) picture.recycle();
            return;
        }
        // A second invocation cannot add context to a pending or visible dialog.
        if (steps.pendingSheet() || sheet != null) {
            if (picture != null) picture.recycle();
            if (sheet != null && !steps.writing()) write();
            return;
        }
        locked = false;
        dropPicture();
        Bitmap readable = readable(picture);
        subject = new Subject<>(editor, photo ? readable : withoutCard(readable), photo);
        if (state != null
                && draft == null
                && state.settled()
                && SystemClock.elapsedRealtime() - endedAt > KEEP_MS) forget(false);
        remote = false;
        peer = PeerSettings.selected(app);
        if (unasked()) startOver();
        else if (unlinked()) forget(false);
        if (state != null
                && state.settled()
                && draft == null
                && !selection().equals(state.selection)) startOver();
        steps.ask();
        opening = true;
        closing = false;
        // A fresh prompt supersedes any recovery notification for the previous conversation.
        changed();
        if (sheet != null || phone.active() || draft != null) return;
        if (panel == null) fallback();
        else {
            if (photo && readable != null)
                CameraAskActivity.confirmCapture(panel.findViewById(R.id.camera_ask_captured));
            new Covered(panel).watch();
        }
    }

    /** Whether the first question of a conversation was refused, so there is no conversation. */
    private boolean unasked() {
        return state != null && state.editable() && state.threadId.isEmpty();
    }

    /** Whether a finished conversation is on a machine or link that isn't the current one. */
    private boolean unlinked() {
        if (state == null || state.live() || state.local) return false;
        return peer == null
                || !state.environmentId.equals(peer.optString("environmentId"))
                || !state.route.isEmpty() && !state.route.equals(peer.optString("routeId"));
    }

    /** The user can then choose the machine again. */
    private void startOver() {
        remote = !state.local && peer != null;
        // A refused question is still the user's editable prompt.
        forget(true);
    }

    /** Whether the question goes to a linked machine. */
    private boolean away() {
        return state == null ? remote : !state.local;
    }

    /** Whether the picture can go along. Not every linked machine accepts one. */
    private boolean pictureAllowed() {
        return !away()
                || peer != null
                        && peer.optBoolean("attachments")
                        && (state == null
                                || state.environmentId.equals(peer.optString("environmentId")));
    }

    /**
     * Reads the link again just before sending. Returns false if it no longer is what the user saw,
     * and shows how it is now. Nothing was sent then.
     */
    private boolean sameMachine() {
        if (!away()) return true;
        JSONObject shown = peer;
        boolean shownAllowed = pictureAllowed();
        peer = PeerSettings.selected(app);
        boolean same =
                state != null
                        || shown != null
                                && peer != null
                                && shown.optString("routeId").equals(peer.optString("routeId"));
        if (state == null && peer == null) remote = false;
        return same
                && LiveReplySource.sameDisclosure(
                        subject != null && subject.picture != null, shownAllowed, pictureAllowed());
    }

    /** Android may hand out a picture that only the graphics processor can read. */
    private static Bitmap readable(Bitmap picture) {
        if (picture == null || picture.getConfig() != Bitmap.Config.HARDWARE) return picture;
        Bitmap copy = picture.copy(Bitmap.Config.ARGB_8888, false);
        picture.recycle();
        return copy;
    }

    boolean onScreen() {
        return panel != null || tab.shown();
    }

    /**
     * Folds the card once a gesture has its picture, and cuts it out of that picture. Phone Use
     * doesn't trust a text field while another window covers part of its app.
     */
    Bitmap stepAside(Bitmap picture) {
        Bitmap readable = withoutCard(readable(picture));
        if (onScreen()) fold();
        return readable;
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
        int height = LiveReplySource.uncoveredHeight(picture.getHeight(), screen, at[1]);
        if (height == 0) {
            picture.recycle();
            return null;
        }
        Bitmap cut = Bitmap.createBitmap(picture, 0, 0, picture.getWidth(), height);
        if (cut != picture) picture.recycle();
        return cut;
    }

    /** Follows a run that was started in Agents, when the user leaves it. Shows only the chip. */
    void follow(String environment, String thread, String turn) {
        follow(environment, thread, turn, "", true, "");
    }

    /** {@code message} names the run if T3 hasn't given it a turn yet. */
    void follow(
            String environment,
            String thread,
            String turn,
            String message,
            boolean local,
            String route) {
        if (environment.isEmpty() || thread.isEmpty()) return;
        boolean same = state != null && state.sameConversation(environment, thread, local);
        if (same && live()) return;
        if (draft != null) draft.cancel();
        draft = null;
        listen(false);
        closeStream();
        dropPicture();
        subject = null;
        forget(same);
        state = new LiveReplyState(environment, thread);
        state.attached(turn, message, local, route);
        steps.fold();
        attach();
    }

    /**
     * After an update, a restart or a crash. Follows the last run again, or gets the end of it, and
     * the user can go on in the same conversation. The question itself was never saved. An older
     * reply the user has already seen only comes back if they ask for it.
     */
    void restore(boolean asked) {
        // A notification tap can already be queued when a new prompt cancels the notification.
        if (state != null || steps.writing() || subject != null || !written.isEmpty()) return;
        SharedPreferences saved = saved();
        String environment = saved.getString("environment", "");
        String thread = saved.getString("thread", "");
        long age = System.currentTimeMillis() - saved.getLong("at", 0);
        if (environment.isEmpty() || thread.isEmpty() || age < 0 || age > RESTORE_MS) return;
        read = saved.getBoolean("over", false);
        if (!asked && read && age > KEEP_MS) return;
        state = new LiveReplyState(environment, thread);
        state.local = saved.getBoolean("local", true);
        state.machine = saved.getString("machine", "");
        state.route = saved.getString("route", "");
        state.selection = saved.getString("selection", "");
        state.attached(saved.getString("turn", ""));
        state.queued = saved.getBoolean("queued", false);
        if (saved.getBoolean("stopRequested", false)) state.restoreStop();
        state.messageId = saved.getString("message", "");
        if (saved.getBoolean("tab", false)) steps.minimize(true);
        state.reconnect();
        attach();
    }

    private void attach() {
        closeStream();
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
            // The last connection may have ended before Stop got through.
            if (state.stopping()) stream.cancel();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        changed();
    }

    // Asking

    private String selection() {
        String route = !away() ? "" : state != null ? state.route : peer.optString("routeId");
        return ModelPreferences.preferences(app)
                .selection(
                        subject != null,
                        subject != null && subject.photo,
                        route,
                        state == null ? "" : state.selection);
    }

    private void send() {
        String text = written.trim();
        if (text.isEmpty() || held()) return;
        listen(false);
        // A previous run may have finished while the new prompt was open.
        // Require another tap after a change, before sending to the new conversation.
        String model = selection();
        if (state != null && state.settled() && !model.equals(state.selection)) {
            peer = PeerSettings.selected(app);
            startOver();
            steps.ask();
            note = R.string.models_new_thread;
            changed();
            return;
        }
        Subject<Bitmap> about = Subject.forSend(subject, sheet != null || steps.pendingSheet());
        LiveReplySource from = Subject.destination(source, about);
        String prompt = from.prompt(text, about == null);
        if (!SendToAgentInput.messageFits(prompt)) {
            EditText field = panel.findViewById(R.id.live_text);
            field.setError(app.getString(R.string.send_to_agent_message_long));
            return;
        }
        if (!sameMachine()) {
            note = R.string.live_machine_changed;
            // A short screen only has room to say so without the keyboard.
            if (cramped()) panel.getWindowInsetsController().hide(WindowInsets.Type.ime());
            render();
            return;
        }
        // Nothing late from the previous run may reach the new question.
        closeStream();
        main.removeCallbacks(unconfirmed);
        lost = 0;
        if (!pictureAllowed()) dropPicture();
        String route = state == null && remote ? peer.optString("routeId") : null;
        if (state == null) {
            state =
                    new LiveReplyState(
                            remote ? peer.optString("environmentId") : LiveReplyState.LOCAL, "");
            state.selection = model;
            if (remote) {
                state.machine = peer.optString("label");
                state.route = route;
            }
        }
        peer = null;
        remote = false;
        LiveReplyState.Command command =
                new LiveReplyState.Command(
                        UUID.randomUUID().toString(), UUID.randomUUID().toString(), text);
        subject = null;
        written = "";
        note = 0;
        // An answer on its way into the previous field must not be reported for this question.
        if (draft != null) draft.cancel();
        draft = null;
        // Only now, so that a prompt the user closes again leaves the last answer where it belongs.
        // A camera photo supplies context but has no editor behind it.
        source = from;
        edit = Edit.INSERT;
        state.sent(command);
        steps.sent();
        ((EditText) panel.findViewById(R.id.live_text)).setText("");
        // In the full view the window keeps the focus, and with it the keyboard.
        if (steps.full()) panel.getWindowInsetsController().hide(WindowInsets.Type.ime());
        changed();
        LiveReplyState asked = state;
        new Thread(
                        () -> {
                            JSONObject out;
                            try {
                                out = request(asked, command, about, route, prompt);
                            } catch (RuntimeException unreadable) {
                                out = null;
                            }
                            JSONObject ready = out;
                            main.post(() -> ready(asked, command, about, ready));
                        },
                        "live-reply")
                .start();
    }

    private void ready(
            LiveReplyState asked,
            LiveReplyState.Command command,
            Subject<Bitmap> about,
            JSONObject out) {
        if (state != asked || !command.messageId.equals(asked.messageId) || !asked.running())
            return;
        // A fallback can retire the command while its picture is being encoded.
        sentAbout = asked.hasRequest() ? about : null;
        request = asked.hasRequest() ? out : null;
        if (asked.stopping()) {
            asked.unsent();
            ended();
        } else if (request == null) {
            // Nothing was sent, not even without its picture.
            asked.refuse();
            correct();
        } else {
            dispatch();
            return;
        }
        changed();
    }

    /** A refused question goes back into the field, together with its picture. */
    private void correct() {
        ended();
        String restored = state.restoreQuestion(subject != null, written);
        if (restored == null) return;
        written = restored;
        Subject<Bitmap> about = sentAbout;
        JSONObject context = request == null ? null : request.optJSONObject("context");
        String jpeg = context == null ? "" : context.optString("picture");
        if (about != null && about.rewrite) {
            subject = about;
            return;
        }
        if (about == null) return;
        if (jpeg.isEmpty()) {
            // A new chat after a refusal must still use this shortcut's preference.
            subject = new Subject<>(about.from, null, about.photo);
            return;
        }
        byte[] data = Base64.decode(jpeg, Base64.NO_WRAP);
        subject =
                new Subject<>(
                        about.from,
                        BitmapFactory.decodeByteArray(data, 0, data.length),
                        about.photo);
    }

    private void ended() {
        endedAt = SystemClock.elapsedRealtime();
        main.removeCallbacks(unconfirmed);
    }

    private static JSONObject request(
            LiveReplyState state,
            LiveReplyState.Command command,
            Subject<Bitmap> about,
            String route,
            String prompt) {
        try {
            JSONObject out =
                    new JSONObject()
                            .put("environmentId", state.environmentId)
                            .put("threadId", state.threadId)
                            .put("routeId", route)
                            .put("commandId", command.commandId)
                            .put("messageId", command.messageId)
                            .put("text", prompt);
            if (state.threadId.isEmpty() && !state.selection.isEmpty()) {
                String base = ScenarioModels.base(state.selection);
                String effort = ScenarioModels.effort(state.selection);
                int split = base.indexOf('|');
                JSONObject model =
                        new JSONObject()
                                .put("instanceId", base.substring(0, split))
                                .put("model", base.substring(split + 1));
                if (!effort.isEmpty()) {
                    model.put("options", new JSONObject().put("reasoningEffort", effort));
                }
                out.put("modelSelection", model);
            }
            // Only a fresh local shortcut uses the short-lived inbox. An explicit
            // remote project, an existing conversation and the main client stay ordinary.
            if (about != null
                    && state.local
                    && state.threadId.isEmpty()
                    && AgentsStatus.quickChats()) {
                out.put("quickTitle", QuickChat.title(command.text));
            }
            if (about == null || about.rewrite) return out;
            JSONObject context = new JSONObject();
            if (!about.from.label.isEmpty()) context.put("app", about.from.label);
            if (!about.from.name.isEmpty()) context.put("package", about.from.name);
            if (about.picture != null) {
                byte[] jpeg = AskActivity.jpeg(about.picture);
                about.picture.recycle();
                // The user was told that it goes along, so it never stays behind silently.
                if (jpeg == null) throw new IllegalStateException();
                context.put("picture", Base64.encodeToString(jpeg, Base64.NO_WRAP));
            }
            return context.length() == 0 ? out : out.put("context", context);
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private void dispatch() {
        closeStream();
        stream = new ReplyStream(app, this::onSnapshot);
        stream.start(request);
    }

    private void offered(View button) {
        if (state == null
                || panel == null
                || button != panel.findViewById(R.id.live_offer)
                || !button.isShown()
                || !wanted()
                || locked()
                || steps.writing()) return;
        switch (state.offer()) {
            case OPEN_CHAT:
                openChat();
                return;
            case CHECK_STATUS:
                if (state.checkStatus()) {
                    lost = 0;
                    attach();
                }
                return;
            case NEW_CHAT:
                peer = PeerSettings.selected(app);
                startOver();
                steps.ask();
                opening = true;
                changed();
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
                if (canUndo() || canInsert()) insert();
                else {
                    String text = copyText();
                    if (text != null) copy(text);
                }
        }
    }

    void stop() {
        if (draft != null) {
            draft.cancel();
            edit = edit.prepared("stopped");
            if (edit == Edit.CLOSED) retireField();
            inserted(R.string.live_insert_stopped);
            return;
        }
        if (state == null || !state.live() || state.stopping()) return;
        state.stop();
        if (stream != null) stream.cancel();
        main.postDelayed(unconfirmed, STOP_MS);
        changed();
    }

    /** The agent's machine never confirmed Stop. */
    private void stopLost() {
        if (state == null || !state.stopping()) return;
        state.stopLost();
        ended();
        changed();
    }

    // Putting the answer into the app it was asked over

    /** The field of the last question, if it was asked over this app. */
    String field(String name) {
        return inserted != null && inserted.equals(source.field) && source.name.equals(name)
                ? inserted
                : null;
    }

    private boolean canUndo() {
        return edit.canUndo(source, inserted);
    }

    private boolean canInsert() {
        return edit == Edit.INSERT && state != null && source.insertText(state) != null;
    }

    private void invalidateDraft() {
        if (draft != null) {
            draft.cancel();
            draft = null;
            note = R.string.live_insert_stopped;
        }
        retireField();
    }

    private void retireField() {
        edit = Edit.CLOSED;
        source = source.withoutReplacement(source.field);
        inserted = null;
    }

    /** Only from a tap, after the user could read the text. Phone Use checks the field itself. */
    private void insert() {
        Edit action = edit;
        String text = source.insertText(state);
        DraftPermit permit = new DraftPermit(app, source.field);
        draft = permit;
        changed();
        permit.prepare(
                source.name,
                ready -> {
                    if (draft != permit) return;
                    edit = action.prepared(ready);
                    if (!"ready".equals(ready)) {
                        if (edit == Edit.CLOSED) retireField();
                        if ("stopped".equals(ready)) inserted(R.string.live_insert_stopped);
                        else if ("stale".equals(ready)) inserted(R.string.live_insert_stale);
                        else
                            inserted(
                                    action == Edit.UNDO
                                            ? R.string.live_undo_refused
                                            : R.string.live_insert_refused);
                        return;
                    }
                    if (action == Edit.UNDO) permit.undo(result -> edited(permit, action, result));
                    else permit.apply(text, result -> edited(permit, action, result));
                });
    }

    private void edited(DraftPermit permit, Edit action, String result) {
        if (draft != permit) return;
        edit = action.completed(source, result);
        if ("applied".equals(result)) {
            if (action == Edit.UNDO) retireField();
            else inserted = source.field;
            inserted(action == Edit.UNDO ? R.string.live_undone : R.string.live_inserted);
        } else {
            retireField();
            inserted(
                    "stale".equals(result)
                            ? R.string.live_insert_stale
                            : R.string.live_insert_unclear);
        }
    }

    private String copyText() {
        boolean stale = note == R.string.live_insert_stale;
        if (state == null || (note != 0 && !stale)) return null;
        return source.copyText(state, stale);
    }

    /** Only from Copy reply. Keep the text out of the system clipboard preview. */
    private void copy(String text) {
        ClipData clip = ClipData.newPlainText(app.getString(R.string.live_title), text);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
        app.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        note = R.string.live_copied;
        changed();
    }

    private void inserted(int result) {
        draft = null;
        note = result;
        raise();
        changed();
    }

    /** Shows the card again, but never lets one wait to jump up over something else later. */
    private void raise() {
        if (locked || !screens.isEmpty()) steps.fold();
        else steps.raise();
    }

    // Snapshots

    private void onSnapshot(JSONObject s) {
        if (state == null) return;
        boolean was = state.live();
        boolean refused = s.has("accepted") && !s.optBoolean("accepted", true);
        if (lost(s, refused)) return;
        if (!state.apply(
                s.optLong("seq"),
                string(s, "environmentId"),
                string(s, "threadId"),
                string(s, "turnId"),
                string(s, "state"),
                string(s, "text"),
                s.optBoolean("truncated"),
                string(s, "reason"),
                string(s, "kind"),
                refused,
                s.optString("promptId", ""))) return;
        state.matchTimeline(string(s, "promptId"), string(s, "timelinePromptId"));
        String title = name(s, "title"), machine = name(s, "environment");
        if (!title.isEmpty()) state.title = title;
        if (!machine.isEmpty()) state.machine = machine;
        if (was && !state.live()) {
            ended();
            // It isn't news a second time.
            if (read) state.seen = true;
            read = false;
        }
        if (state.editable()) correct();
        changed();
    }

    private static String string(JSONObject from, String key) {
        return from.isNull(key) ? "" : from.optString(key);
    }

    /** A name from another machine, without anything that could disguise it. */
    private static String name(JSONObject from, String key) {
        String name = string(from, key).replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim();
        return name.length() <= MAX_NAME ? name : name.substring(0, MAX_NAME) + "…";
    }

    /**
     * The connection to the phone's T3 service can end before the run does, for example when the
     * service restarts. That looks like a failure, so look at the run again before saying so. This
     * only watches. It never sends the question again.
     */
    private boolean lost(JSONObject s, boolean refused) {
        if (!"failed".equals(s.optString("state"))) {
            if (!state.stopping()) lost = 0;
            return false;
        }
        if (!"other".equals(s.optString("reason"))
                || refused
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
        // A new Phone Use task clears the controller's draft handles.
        if (active) invalidateDraft();
        // Stop on the Phone Use bar ends the whole request.
        if (!active && "stopped".equals(ended) && draft == null) stop();
        if (!active
                && steps.place() == LiveReplySteps.Place.CHIP
                && state != null
                && !state.running()) raise();
        changed();
        if (!active && panel != null) phone.shown();
    }

    // What the user does with the card

    void show() {
        if (state == null) return;
        closing = false;
        locked = locked();
        steps.restore();
        changed();
    }

    /** Out of the way for another screen, or on its way into a picture. */
    private void fold() {
        listen(false);
        steps.fold();
        if (state == null) dropPicture();
        changed();
    }

    /** The user puts it away. The conversation and any unsent text stay. */
    private void minimize() {
        listen(false);
        leavePrompt();
        steps.minimize(state != null);
        changed();
    }

    /**
     * A prompt without text leaves nothing to come back to. Otherwise its picture stays with it.
     */
    private void leavePrompt() {
        if (state != null && !written.trim().isEmpty()) return;
        dropPicture();
        subject = null;
    }

    @Override
    public void onTabTap() {
        moved(this::show);
    }

    @Override
    public void onTabAway() {
        fold();
    }

    /** Only for the Close button. Unsent text needs a second tap. */
    private void close() {
        if (!closing && !written.trim().isEmpty()) {
            closing = true;
            // A double tap has not read the question yet.
            movedAt = SystemClock.uptimeMillis();
            draw();
            return;
        }
        moved(this::dismiss);
    }

    /**
     * Changes the card's shape for a tap. A quick second tap must neither press a button that takes
     * the place of the first one, nor reach the app where the card was.
     */
    private void moved(Runnable change) {
        Rect was = new Rect();
        Context host = window;
        if (panel != null) {
            View card = (View) panel.getParent();
            int[] at = new int[2];
            card.getLocationOnScreen(at);
            was.set(at[0], at[1], at[0] + card.getWidth(), at[1] + card.getHeight());
        }
        change.run();
        movedAt = SystemClock.uptimeMillis();
        if (host != null && !(host instanceof ReplySheetActivity)) LiveReplyShield.cover(host, was);
    }

    /** The notification has no discard prompt. Leave unsent text available on the card. */
    void dismissFromNotification() {
        if (state == null && steps.writing()) return;
        if (written.trim().isEmpty()) dismiss();
        else if (state != null) minimize();
    }

    private void dismiss() {
        listen(false);
        if (draft != null) draft.cancel();
        draft = null;
        closeStream();
        main.removeCallbacks(unconfirmed);
        forget(false);
        dropPicture();
        subject = null;
        steps.fold();
        changed();
    }

    void openChat() {
        if (state == null || !state.named() || locked()) return;
        T3Activity.openThread(app, state.environmentId, state.threadId);
        // The chat shows a finished conversation from here on. Only unsent text is worth keeping.
        if (state.settled() && written.trim().isEmpty()) dismiss();
        else fold();
    }

    /** Whether there is anything to read besides the message field. */
    private boolean hasText() {
        return state != null && !state.turns.isEmpty();
    }

    @Override
    public void onDragUp() {
        if (!steps.up(hasText())) return;
        closing = false;
        // Reading needs the room. A tap on the field brings the keyboard back.
        opening = false;
        if (typing && panel != null)
            panel.getWindowInsetsController().hide(WindowInsets.Type.ime());
        render();
    }

    @Override
    public void onDragDown() {
        closing = false;
        if (steps.full()) {
            steps.down(state != null);
            render();
        } else minimize();
    }

    @Override
    public boolean onBack() {
        // A picture or file that is open in T3's page closes first.
        if (steps.full() && !steps.writing() && page != null && page.ready()) {
            LiveReplyPage shown = page;
            shown.back(
                    () -> {
                        if (page == shown && steps.full() && !steps.writing()) goBack();
                    });
            return true;
        }
        return goBack();
    }

    private boolean goBack() {
        boolean writing = steps.writing();
        if (!steps.back(state != null)) {
            if (sheet == null) return false;
            fold();
            return true;
        }
        closing = false;
        if (writing) {
            listen(false);
            leavePrompt();
        }
        changed();
        return true;
    }

    private void write() {
        peer = PeerSettings.selected(app);
        if (unasked()) {
            startOver();
            steps.ask();
        } else steps.write();
        opening = true;
        changed();
    }

    // Speech

    private void listen(boolean on) {
        if (listening == on) return;
        listening = on;
        if (on) spokenAfter = written.trim();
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
            written = spokenAfter.isEmpty() ? text : spokenAfter + " " + text;
            if (panel != null) {
                EditText field = panel.findViewById(R.id.live_text);
                field.setText(written);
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
        // First, because an ended run no longer hides the card for Phone Use.
        phone.watch(live());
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
                                "" + state.stopping(),
                                "" + (draft != null),
                                "" + steps.place());
        if (now.equals(told)) return;
        told = now;
        // A new conversation has nothing to return to until T3 has named it.
        if (state != null && !state.threadId.isEmpty()) {
            saved().edit()
                    .putLong("at", System.currentTimeMillis())
                    .putString("environment", state.environmentId)
                    .putBoolean("local", state.local)
                    .putString("machine", state.machine)
                    .putString("route", state.route)
                    .putString("selection", state.selection)
                    .putBoolean("stopRequested", state.stopRequested())
                    .putBoolean("over", state.settled() && state.seen)
                    .putString("thread", state.threadId)
                    .putString("turn", state.turnId)
                    .putBoolean("queued", state.queued)
                    .putString("message", state.messageId)
                    .putBoolean("tab", steps.place() == LiveReplySteps.Place.TAB)
                    .apply();
        } else {
            saved().edit().clear().apply();
        }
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
        } else {
            channel(notes);
            notes.notify(NOTIFICATION, notification());
        }
        settle();
    }

    /** The service has started. */
    void serve(ReplyService started) {
        service = started;
        serviceOn = true;
        settle();
    }

    void left(ReplyService ended) {
        if (service != ended) return;
        service = null;
        serviceOn = false;
    }

    /** Leaves the foreground once there is nothing left to wait for. */
    private void settle() {
        // Android is still starting it otherwise, and it settles then.
        if (live() || service == null) return;
        ReplyService over = service;
        service = null;
        serviceOn = false;
        over.stopForeground(
                state == null
                        ? android.app.Service.STOP_FOREGROUND_REMOVE
                        : android.app.Service.STOP_FOREGROUND_DETACH);
        over.stopSelf();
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
            if (state.stopping()) line = R.string.live_stopping;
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
        if (state != null && state.stopping()) {
            // It is on its way.
        } else if (live()) out.addAction(button(R.string.live_stop, ReplyService.STOP, 3));
        else out.addAction(button(R.string.live_dismiss, ReplyService.DISMISS, 2));
        if (state != null && state.named())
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

    private void forget(boolean keepPrompt) {
        if (!keepPrompt) written = spokenAfter = "";
        // A prompt already on screen can outlive its conversation.
        if (subject != null && inserted != null) {
            subject =
                    new Subject<>(
                            subject.from.withoutReplacement(inserted),
                            subject.picture,
                            subject.photo);
        }
        state = null;
        read = false;
        clearContext();
    }

    /** Keep the conversation and its observation IDs separate from permissions to reuse input. */
    private void clearContext() {
        if (state != null) state.discardRequest();
        request = null;
        sentAbout = null;
        source = LiveReplySource.NONE;
        inserted = null;
        edit = Edit.CLOSED;
        closing = false;
        note = 0;
    }

    private void closeStream() {
        if (stream != null) stream.close();
        stream = null;
    }

    private void dropPicture() {
        if (panel != null) ((ImageView) panel.findViewById(R.id.live_picture)).setImageBitmap(null);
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
            invalidateDraft();
            // It waits in the status bar, and never opens by itself over what comes next.
            if (steps.card()) steps.fold();
            changed();
        } else render();
    }

    /** Agents shows the same conversation better than a card would, so there the card folds. */
    private final class Chat implements Application.ActivityLifecycleCallbacks {
        private void seen(Activity activity, boolean open) {
            // The camera hands its photo to the card and closes.
            if (activity instanceof CameraAskActivity || activity instanceof ReplySheetActivity)
                return;
            if (open) screens.add(activity);
            else if (!screens.remove(activity)) return;
            if (open
                    && activity instanceof T3Activity
                    && steps.place() != LiveReplySteps.Place.CHIP) {
                steps.fold();
                changed();
            } else render();
        }

        @Override
        public void onActivityStarted(Activity activity) {}

        @Override
        public void onActivityStopped(Activity activity) {
            seen(activity, false);
        }

        @Override
        public void onActivityCreated(Activity activity, Bundle state) {}

        @Override
        public void onActivityResumed(Activity activity) {
            seen(activity, true);
        }

        @Override
        public void onActivityPaused(Activity activity) {
            seen(activity, false);
        }

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle state) {}

        @Override
        public void onActivityDestroyed(Activity activity) {
            seen(activity, false);
        }
    }

    // Window

    private boolean wanted() {
        return steps.card() && clear() && (state != null || steps.writing());
    }

    /** Whether nothing else needs the screen for itself. */
    private boolean clear() {
        return !locked && (sheet != null || screens.isEmpty()) && draft == null && !phone.active();
    }

    /** The word beside the mark on the tab, as in the status bar. */
    private String news() {
        if (state.phase == LiveReplyState.Phase.WAITING)
            return app.getString(R.string.live_your_turn);
        return state.running() || state.seen ? "" : app.getString(R.string.live_ready);
    }

    private void render() {
        if (steps.pendingSheet()) return;
        if (sheet != null && !wanted()) {
            // While the panel can still let go of it.
            dropPicture();
            remove();
            // The dialog belongs to one invocation. Never pair its unsent text with
            // a different app's screenshot on the next gesture.
            written = spokenAfter = "";
            subject = null;
            sheet.finish();
            sheet = null;
        }
        if (steps.place() == LiveReplySteps.Place.TAB && state != null && clear()) tab.show(news());
        else tab.hide();
        if (!wanted()) {
            remove();
            return;
        }
        if (panel == null && !add()) return;
        if (state != null && !state.running()) state.seen = true;
        draw();
    }

    /**
     * A few system screens, such as permission dialogs and the contact editor, make Android hide
     * every overlay, and it doesn't tell this app. The prompt then never gets focus. What the user
     * types would go to the screen behind it, so move only the typed prompt to a regular dialog.
     */
    private final class Covered implements Runnable {
        private final LiveReplyPanel prompt;

        Covered(LiveReplyPanel prompt) {
            this.prompt = prompt;
        }

        /** Focus follows the first frame, which can take over a second in a new process. */
        void watch() {
            if (covered != null) main.removeCallbacks(covered);
            covered = this;
            prompt.getViewTreeObserver()
                    .registerFrameCommitCallback(
                            () ->
                                    main.post(
                                            () -> {
                                                if (covered == this)
                                                    main.postDelayed(this, COVERED_MS);
                                            }));
            main.postDelayed(this, UNDRAWN_MS);
        }

        @Override
        public void run() {
            main.removeCallbacks(this);
            if (covered != this) return;
            covered = null;
            if (panel == prompt) fallback();
        }
    }

    private void fallback() {
        if (locked() || !steps.requestSheet(panel != null && panel.hasWindowFocus())) return;
        listen(false);
        ScreenCapture.clear();
        // Never carry an editor handle, selection or rewrite into the fallback.
        clearContext();
        // Keep the picture of this prompt, which the dialog shows with its Remove button, and
        // which shortcut was invoked, for its model preference.
        if (subject != null) subject = Subject.forSend(subject, true);
        remove();
        start(new Intent(app, ReplySheetActivity.class));
    }

    void attach(ReplySheetActivity activity) {
        if (!steps.takeSheet() || locked() || phone.active() || draft != null) {
            activity.finish();
            return;
        }
        sheet = activity;
        opening = true;
        render();
    }

    void detach(ReplySheetActivity activity) {
        if (sheet == activity) fold();
    }

    private void rebuild() {
        tab.hide();
        // Someone who is typing goes on typing after the rotation.
        if (typing && steps.writing()) opening = true;
        remove();
        render();
    }

    private boolean add() {
        Display display =
                app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        window =
                sheet != null
                        ? sheet
                        : new ContextThemeWrapper(
                                app.createDisplayContext(display)
                                        .createWindowContext(
                                                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                                                null),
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
                        | (steps.writing() && !shallow()
                                ? WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                                : 0);
        wire();
        place();
        if (sheet != null) {
            sheet.setContentView(host);
            AssistActivity.placePanel(sheet);
            return true;
        }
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
        // The whole conversation is read like a screen of its own. It takes Back, and a tap beside
        // it makes it smaller without reaching the app.
        if (steps.full())
            return WindowManager.LayoutParams.FLAG_DIM_BEHIND
                    | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        int flags =
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        // Both flags together leave the keyboard to the app, but above this window. With only the
        // first one, the card would cover the keys the user is typing on.
        if (steps.writing()) return flags;
        // A touch on the app ends the user's hold on the card. The app still gets that touch.
        return steps.held()
                ? flags | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                : flags
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM;
    }

    private void remove() {
        // A discard confirmation belongs only to the visible card that asked for it.
        closing = false;
        if (panel == null) return;
        LiveReplyPanel old = panel;
        View host = (View) old.getParent();
        panel = null;
        closePage();
        drawn = null;
        growing = null;
        typing = false;
        old.listen(null);
        if (sheet == null) window.getSystemService(WindowManager.class).removeViewImmediate(host);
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
        params.dimAmount = .4f;
        float share = steps.full() ? .82f : screen.width() > screen.height() ? .6f : .4f;
        // The user is typing in the app. Leave its text field visible.
        if (typing && look() == Look.SMALL) share = note == 0 && !closing ? .25f : .3f;
        panel.limit(Math.round(screen.height() * share), steps.full(), steps.full() && paged());
    }

    /** Whether the screen is too short for the whole prompt above a keyboard, as in landscape. */
    private boolean shallow() {
        return window.getSystemService(WindowManager.class)
                        .getMaximumWindowMetrics()
                        .getBounds()
                        .height()
                < dp(480);
    }

    /** Then the field is all that fits while the user types. */
    private boolean cramped() {
        return panel != null && typing && steps.writing() && shallow();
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

        /** The whole conversation gets touches beside itself. The small card only hears of them. */
        @Override
        public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                closing = false;
                steps.leave();
                if (panel != null) LiveReply.this.draw();
                return true;
            }
            boolean beside =
                    event.getX() < 0
                            || event.getY() < 0
                            || event.getX() >= getWidth()
                            || event.getY() >= getHeight();
            if (event.getActionMasked() == MotionEvent.ACTION_UP && beside && steps.full())
                moved(LiveReply.this::onDragDown);
            return true;
        }

        /** The keyboard only opens for a focused window, once it is connected to the field. */
        @Override
        public void onWindowFocusChanged(boolean focused) {
            super.onWindowFocusChanged(focused);
            if (focused) post(LiveReply.this::keyboard);
        }
    }

    /** Once for every prompt. After that it is the user who opens and closes the keyboard. */
    private void keyboard() {
        if (panel == null || !steps.writing() || !opening) return;
        opening = false;
        EditText field = panel.findViewById(R.id.live_text);
        field.requestFocus();
        // First show what goes along and where to. A tap on the field opens the keyboard.
        if (shallow()) return;
        app.getSystemService(InputMethodManager.class).showSoftInput(field, 0);
    }

    private void wire() {
        on(R.id.live_reply, v -> write());
        on(R.id.live_offer, this::offered);
        on(R.id.live_stop, v -> stop());
        on(R.id.live_chat, v -> openChat());
        on(R.id.live_header_chat, v -> openChat());
        // Not offered during a run, which it would lose track of.
        on(R.id.live_close, v -> close());
        on(R.id.live_minimize, v -> moved(this::minimize));
        on(R.id.live_size, v -> moved(steps.full() ? this::onDragDown : this::onDragUp));
        on(R.id.live_name, v -> onDragUp());
        on(R.id.live_more, v -> onDragUp());
        on(R.id.live_send, v -> send());
        on(
                R.id.live_rewrite,
                v -> {
                    if (!steps.writing() || subject == null || subject.from.excerpt == null) return;
                    moved(
                            () -> {
                                dropPicture();
                                subject.rewrite = !subject.rewrite;
                                draw();
                            });
                });
        on(
                R.id.live_machine,
                v -> {
                    if (state != null || peer == null) return;
                    remote = !remote;
                    note = 0;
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
                    public void beforeTextChanged(
                            CharSequence s, int start, int count, int after) {}

                    @Override
                    public void onTextChanged(CharSequence s, int start, int before, int count) {}

                    @Override
                    public void afterTextChanged(Editable text) {
                        // The keyboard can still commit its last word after the question was sent.
                        if (!steps.writing()
                                || panel == null
                                || panel.findViewById(R.id.live_text) != field) return;
                        written = text.toString();
                        if (panel != null) sendable();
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
        return !steps.full();
    }

    private void actions() {
        panel.setAccessibilityDelegate(
                new View.AccessibilityDelegate() {
                    @Override
                    public void onInitializeAccessibilityNodeInfo(
                            View host, android.view.accessibility.AccessibilityNodeInfo info) {
                        super.onInitializeAccessibilityNodeInfo(host, info);
                        if (steps.full()) add(info, R.id.live_collapse, R.string.live_collapse);
                        else if (hasText()) add(info, R.id.live_expand, R.string.live_expand);
                        if (state != null) add(info, R.id.live_fold, R.string.live_minimize);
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
                        else if (action == R.id.live_fold) minimize();
                        else return super.performAccessibilityAction(host, action, args);
                        return true;
                    }
                });
    }

    private void on(int id, View.OnClickListener listener) {
        panel.findViewById(id)
                .setOnClickListener(
                        v -> {
                            if (SystemClock.uptimeMillis() - movedAt < QUIET_MS) return;
                            if (id != R.id.live_close) closing = false;
                            listener.onClick(v);
                        });
    }

    private void visible(int id, boolean on) {
        panel.findViewById(id).setVisibility(on ? View.VISIBLE : View.GONE);
    }

    // Contents

    private void draw() {
        boolean compose = steps.writing(), full = steps.full();
        params.flags = flags();
        place();
        if (sheet == null)
            window.getSystemService(WindowManager.class)
                    .updateViewLayout((View) panel.getParent(), params);
        panel.setAccessibilityPaneTitle(
                app.getString(
                        compose && state == null ? R.string.live_pane_ask : R.string.live_pane));

        header(compose, full);
        body(full, compose);
        page(full);

        LiveReplyState.Offer offer = state == null ? LiveReplyState.Offer.NONE : state.offer();
        boolean waiting = offer == LiveReplyState.Offer.OPEN_CHAT;
        panel.setActivated(waiting && !compose);
        status(compose);

        visible(R.id.live_actions, !compose);
        // Also while it waits for the user: closing the card would lose track of the request.
        boolean running = state != null && state.live();
        visible(R.id.live_stop, running && !state.stopping());
        visible(R.id.live_chat, !full && !waiting && state != null && state.named());
        visible(R.id.live_header_chat, full && state.named());
        visible(R.id.live_close, !running);
        TextView reply = panel.findViewById(R.id.live_reply);
        boolean unsent = !written.trim().isEmpty();
        // While it works there is nothing to reply to yet, but the row keeps its shape.
        reply.setVisibility(
                unsent || state != null && state.canReply() ? View.VISIBLE : View.INVISIBLE);
        text(R.id.live_reply, unsent ? written.trim() : app.getString(R.string.live_reply));
        reply.setContentDescription(
                unsent ? app.getString(R.string.live_unsent, written.trim()) : null);
        reply.setTextColor(window.getColor(unsent ? R.color.jos_text : R.color.jos_text_muted));
        int label = label(offer);
        visible(R.id.live_offer, label != 0 && !compose);
        if (label != 0) text(R.id.live_offer, app.getString(label));

        visible(R.id.live_compose, compose);
        boolean canRewrite = compose && subject != null && subject.from.excerpt != null;
        boolean rewriting = canRewrite && subject.rewrite;
        visible(R.id.live_rewrite, canRewrite);
        visible(R.id.live_excerpt, rewriting);
        text(R.id.live_excerpt, rewriting ? subject.from.excerpt : "");
        if (canRewrite) {
            int action =
                    subject.from.selection
                            ? (rewriting
                                    ? R.string.live_remove_selection
                                    : R.string.live_rewrite_selection)
                            : (rewriting
                                    ? R.string.live_remove_message
                                    : R.string.live_rewrite_message);
            text(R.id.live_rewrite, app.getString(action));
            panel.findViewById(R.id.live_rewrite).setActivated(rewriting);
        }
        boolean picture = compose && subject != null && subject.picture != null;
        boolean cramped = cramped();
        visible(R.id.live_picture_row, picture && !cramped);
        visible(R.id.camera_ask_captured, picture && subject.photo);
        ImageView shown = panel.findViewById(R.id.live_picture);
        shown.setImageBitmap(picture ? subject.picture : null);
        shown.setAlpha(pictureAllowed() ? 1 : .4f);
        if (picture) {
            shown.setContentDescription(app.getString(R.string.live_picture, subject.from.label));
            text(
                    R.id.live_picture_note,
                    !pictureAllowed()
                            ? app.getString(
                                    R.string.live_picture_stays,
                                    state == null ? peer.optString("label") : machine())
                            : app.getString(
                                    subject.photo
                                            ? R.string.live_photo_note
                                            : R.string.live_picture_note));
        }
        // A new conversation can choose. A follow-up stays where the conversation is.
        boolean choice = state == null && peer != null;
        boolean moved = note == R.string.live_machine_changed;
        visible(R.id.live_machine, compose && !cramped && (choice || away() || moved));
        TextView machine = panel.findViewById(R.id.live_machine);
        machine.setClickable(choice);
        machine.setCompoundDrawablesRelativeWithIntrinsicBounds(
                0, 0, choice ? R.drawable.live_ic_switch : 0, 0);
        text(R.id.live_machine, machine());
        if (!compose) return;
        visible(R.id.live_mic, voice.available());
        panel.findViewById(R.id.live_mic).setActivated(listening);
        EditText field = panel.findViewById(R.id.live_text);
        field.setHint(state == null ? R.string.live_ask_hint : R.string.live_reply);
        if (!field.getText().toString().equals(written)) field.setText(written);
        sendable();
        if (panel.hasWindowFocus()) keyboard();
        else field.requestFocus();
    }

    /** What this is, and the controls for its size. */
    private void header(boolean compose, boolean full) {
        // A short screen with a keyboard only has room for the field.
        visible(R.id.live_header, state != null && !cramped());
        if (state == null) return;
        TextView name = panel.findViewById(R.id.live_name);
        // While the user types here or in the app there is no room for a line of its own.
        boolean preview = (compose || typing) && !full && hasText();
        if (preview) {
            text(
                    R.id.live_name,
                    app.getString(
                            state.answer().isEmpty()
                                    ? R.string.live_expand
                                    : R.string.live_full_answer));
        } else {
            String machine = machine();
            // T3 names a thread only after its first answer.
            boolean named = !state.title.isEmpty() && !state.title.equals("New thread");
            text(R.id.live_name, named ? state.title + " · " + machine : machine);
        }
        name.setTextColor(window.getColor(preview ? R.color.jos_accent : R.color.jos_text_muted));
        name.setClickable(preview);
        visible(R.id.live_size, hasText());
        ImageView size = panel.findViewById(R.id.live_size);
        size.setImageResource(full ? R.drawable.live_ic_collapse : R.drawable.live_ic_expand);
        size.setContentDescription(
                app.getString(full ? R.string.live_collapse : R.string.live_expand));
    }

    /** Whether a question has to wait for the end of the current answer. */
    private boolean held() {
        return state != null && !state.canReply();
    }

    private void sendable() {
        panel.findViewById(R.id.live_send).setEnabled(!held() && !written.trim().isEmpty());
    }

    private String machine() {
        if (!away()) return app.getString(R.string.live_on_phone);
        if (state != null)
            return state.machine.isEmpty()
                    ? app.getString(R.string.live_other_machine)
                    : state.machine;
        String name = peer.optString("label"), project = peer.optString("project");
        return project.isEmpty() || project.equals(name) ? name : name + " · " + project;
    }

    private int label(LiveReplyState.Offer offer) {
        switch (offer) {
            case OPEN_CHAT:
                return R.string.live_open_chat;
            case CHECK_STATUS:
                return R.string.live_check_status;
            case SIGN_IN:
                return R.string.live_sign_in;
            case SEND_AGAIN:
                return R.string.live_send_again;
            case NEW_CHAT:
                return R.string.live_new_chat;
            default:
                if (canUndo()) return R.string.live_undo;
                if (!canInsert()) return copyText() == null ? 0 : R.string.live_copy;
                if (source.excerpt != null)
                    return source.selection
                            ? R.string.live_replace_selection
                            : R.string.live_replace_message;
                return source.field != null && source.field.equals(inserted)
                        ? R.string.live_insert_again
                        : R.string.live_insert;
        }
    }

    private void status(boolean compose) {
        int line = 0;
        if (compose) {
            if (listening) line = R.string.live_listening;
            else if (sheet != null
                    && note == 0
                    && !held()
                    && (subject == null || subject.picture == null)) line = R.string.live_text_only;
        } else if (state.stopping()) {
            line = R.string.live_stopping;
        } else if (state.reconnecting) {
            line = R.string.live_reconnecting;
        } else if (state.phase == LiveReplyState.Phase.SENDING) {
            line = R.string.live_sending;
        } else if (state.phase == LiveReplyState.Phase.WORKING && state.answer().isEmpty()) {
            line = R.string.live_working;
        }
        String said = line == 0 ? "" : app.getString(line);
        if (line == 0 && note == 0 && below(compose)) said = app.getString(problem(), machine());
        if (line == 0 && note != 0) {
            said = app.getString(note, source.label);
        }
        // Close asked first, because there is unsent text.
        if (closing && !compose) said = app.getString(R.string.live_discard);
        if (compose && said.isEmpty() && held())
            said =
                    state.phase == LiveReplyState.Phase.WAITING || state.observationLost()
                            ? app.getString(problem(), machine())
                            : app.getString(
                                    state.stopUnclear()
                                            ? R.string.live_stop_unclear
                                            : R.string.live_held);
        visible(R.id.live_status, !said.isEmpty() && !cramped());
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
                // The chat on the phone may not be paired with that machine. The user can still
                // answer there.
                if ("approval".equals(state.kind))
                    return away() ? R.string.live_approval_away : R.string.live_approval;
                return away() ? R.string.live_waiting_away : R.string.live_waiting;
            case STOPPED:
                return R.string.live_stopped;
            case DONE:
                return state.answer().isEmpty() ? R.string.live_no_text : 0;
            case FAILED:
                if (state.stopUnclear()) return R.string.live_stop_unclear;
                if ("signed_out".equals(state.reason)) return R.string.live_signed_out;
                if ("limit".equals(state.reason)) return R.string.live_limit;
                if (state.editable() && "model_unavailable".equals(state.reason))
                    return R.string.models_refused;
                if (state.editable()) return R.string.live_refused;
                if (!state.answer().isEmpty()) return R.string.live_broken;
                if (state.reason.isEmpty()) return R.string.live_failed_long;
                if (state.offer() != LiveReplyState.Offer.SEND_AGAIN)
                    return R.string.live_check_before_asking;
                return "offline".equals(state.reason)
                        ? R.string.live_offline
                        : R.string.live_not_confirmed;
            default:
                return 0;
        }
    }

    /** The short card cuts a long answer, and T3's page doesn't know. How it ended goes below. */
    private boolean below(boolean compose) {
        if (compose || problem() == 0) return false;
        if (look() == Look.FULL) return page != null && page.ready();
        return !state.answer().isEmpty();
    }

    // T3's own page

    /** Whether T3 can draw this conversation. Otherwise the card's own text stays. */
    private boolean paged() {
        return state != null
                && state.named()
                && (page == null
                        || !page.closed()
                        || page.worked()
                        || !page.shows(state.environmentId, state.threadId));
    }

    private void page(boolean full) {
        boolean same =
                page != null && state != null && page.shows(state.environmentId, state.threadId);
        // A page that was lost gets another chance, at the latest when the conversation is opened
        // again. One that never worked must not start over and over.
        if (page != null && (!same || page.closed() && (!full || page.worked()))) closePage();
        boolean wanted = full && paged();
        if (wanted && page == null) {
            page =
                    new LiveReplyPage(
                            window, state.environmentId, state.threadId, !state.local, pages);
            FrameLayout.LayoutParams inside = new FrameLayout.LayoutParams(-1, -1);
            // The card's border stays visible beside it.
            inside.setMargins(dp(2), 0, dp(2), 0);
            ((ViewGroup) panel.findViewById(R.id.live_frame)).addView(page, inside);
        }
        if (page != null) page.setVisibility(wanted ? View.VISIBLE : View.GONE);
        if (wanted) page.follow(state.turns.size(), !state.running(), state.pagePrompt());
        View text = panel.findViewById(R.id.live_scroll);
        if (text.getVisibility() != View.GONE)
            text.setVisibility(wanted && page.ready() ? View.INVISIBLE : View.VISIBLE);
    }

    private void closePage() {
        LiveReplyPage old = page;
        page = null;
        if (old == null) return;
        if (old.getParent() != null) ((ViewGroup) old.getParent()).removeView(old);
        old.close();
    }

    private final LiveReplyPage.Listener pages =
            new LiveReplyPage.Listener() {
                @Override
                public void onPage() {
                    if (panel != null) draw();
                }

                @Override
                public void onLink(Uri link) {
                    if (panel == null || !steps.full()) return;
                    moved(LiveReply.this::onDragDown);
                    try {
                        start(
                                new Intent(Intent.ACTION_VIEW, link)
                                        .addCategory(Intent.CATEGORY_BROWSABLE));
                    } catch (android.content.ActivityNotFoundException noBrowser) {
                        // The link stays in the text, where it can be copied.
                    }
                }
            };

    private Look look() {
        return steps.full() ? Look.FULL : steps.writing() ? Look.PREVIEW : Look.SMALL;
    }

    private void body(boolean full, boolean compose) {
        LinearLayout body = panel.findViewById(R.id.live_body);
        ScrollView scroll = panel.findViewById(R.id.live_scroll);
        // Once the text is in the app, only the confirmation is left to say.
        Look look = look();
        boolean empty =
                state == null
                        || look == Look.PREVIEW && (state.answer().isEmpty() || cramped())
                        || look == Look.SMALL && note == R.string.live_inserted;
        // Growing text keeps its view, so a reader or screen reader doesn't lose its place.
        if (!empty
                && growing != null
                && drawn == look
                && drawnTurns == state.turns.size()
                && state.running()
                && !state.answer().isEmpty()) {
            boolean atEnd = !full || !scroll.canScrollVertically(1);
            growing.setText(styled(state.answer()));
            if (atEnd) follow(scroll);
            return;
        }
        int turns = state == null ? 0 : state.turns.size();
        // The end of a run must not move the text away from someone who is reading it.
        boolean same = full && drawn == look && drawnTurns == turns;
        int place = same && scroll.canScrollVertically(1) ? scroll.getScrollY() : -1;
        drawn = look;
        growing = null;
        drawnTurns = turns;
        body.removeAllViews();
        visible(R.id.live_more, false);
        scroll.setVisibility(empty ? View.GONE : View.VISIBLE);
        scroll.setVerticalScrollBarEnabled(full);
        if (empty) return;
        View last = null;
        if (full) {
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
                    last = asked;
                }
                if (turn.answer.isEmpty()) continue;
                growing = prose(styled(turn.answer));
                body.addView(growing);
                if (turn.question.isEmpty()) last = growing;
            }
            if (state.answer().isEmpty()) growing = null;
        } else if (!state.answer().isEmpty()) {
            TextView answer = prose(styled(state.answer()));
            if (compose) {
                answer.setMaxLines(2);
                answer.setEllipsize(android.text.TextUtils.TruncateAt.END);
                answer.setTextColor(window.getColor(R.color.jos_text_muted));
            }
            // Only for the finger. Screen readers have the button and the card's own action.
            answer.setOnClickListener(v -> onDragUp());
            answer.setAccessibilityDelegate(PLAIN);
            body.addView(answer);
            if (!compose && state.running()) growing = answer;
            else if (!compose) panel.post(() -> more(answer));
        }
        int problem = compose || below(false) ? 0 : problem();
        if (problem != 0) {
            TextView said = prose(app.getString(problem, machine()));
            if (body.getChildCount() > 0) said.setPadding(0, dp(8), 0, 0);
            said.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            body.addView(said);
        }
        scroll.setVisibility(body.getChildCount() == 0 ? View.GONE : View.VISIBLE);
        // A running answer shows its newest lines. A finished one is read from the start.
        if (place >= 0) scroll.post(() -> scroll.scrollTo(0, place));
        else if (full && last != null && !state.running() && !same) {
            View start = last;
            scroll.post(() -> scroll.scrollTo(0, Math.max(0, start.getTop() - dp(8))));
        } else if (full || growing != null) follow(scroll);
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
        if (panel == null || look() != Look.SMALL || answer.getParent() == null) return;
        View scroll = panel.findViewById(R.id.live_scroll);
        Layout layout = answer.getLayout();
        if (layout == null || scroll.getHeight() == 0) return;
        int bottom = scroll.getHeight() - ((View) answer.getParent()).getPaddingTop();
        int hidden = 0;
        for (int i = layout.getLineCount() - 1; i >= 0 && layout.getLineBottom(i) > bottom; i--)
            hidden++;
        TextView more = panel.findViewById(R.id.live_more);
        if (hidden == 0 || typing) return;
        if (more.getVisibility() != View.VISIBLE) {
            more.setVisibility(View.VISIBLE);
            // The button takes room from the text, so count again with it in place.
            panel.post(() -> more(answer));
        }
        String said = window.getResources().getQuantityString(R.plurals.live_more, hidden, hidden);
        if (!said.contentEquals(more.getText())) more.setText(said);
    }

    /** Text that also takes a tap, without being announced as a button. */
    private static final View.AccessibilityDelegate PLAIN =
            new View.AccessibilityDelegate() {
                @Override
                public void onInitializeAccessibilityNodeInfo(
                        View host, android.view.accessibility.AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(host, info);
                    info.setClickable(false);
                    info.removeAction(
                            android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
                                    .ACTION_CLICK);
                }
            };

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
