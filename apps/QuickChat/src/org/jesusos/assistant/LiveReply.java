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
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PersistableBundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Base64;
import android.view.ViewConfiguration;
import android.view.accessibility.AccessibilityManager;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jesusos.assistant.LiveReplySource.Edit;
import org.jesusos.assistant.LiveReplySource.Subject;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The quick chats over whatever app is open. {@link LiveCard} shows one of them as a prompt, a small
 * card or the whole log, {@link LiveLine} the others as a line at the bottom, and {@link LiveChats}
 * lists them. {@link LiveReplySteps} says how the card opens and shrinks. Nothing takes focus by
 * itself. Everything is gone while the phone is locked, while Phone Use controls the screen, and
 * while this app's own screens are open.
 */
final class LiveReply implements PhoneUseWatch.Listener, LiveLine.Listener, LiveChats.Listener {
    static final int NOTIFICATION = 41;

    private static final String CHANNEL = "live";
    // One connection each. The service allows twice as many.
    private static final int MAX_CHATS = 8;
    private static final int[] RETRY_MS = {1_000, 4_000, 10_000};
    private static final long RESTORE_MS = 6 * 60 * 60_000;
    // A finished chat that the user has read comes back after a restart only for this long.
    private static final long KEEP_MS = 10 * 60_000;
    // After the first frame, or at the latest without one.
    private static final long COVERED_MS = 1000;
    private static final long UNDRAWN_MS = 5000;
    private static final long STOP_MS = 20_000;
    private static final int UNDO_MS = 12_000;
    // The gesture takes its picture and looks for a text field without the line in the way.
    private static final long ASIDE_MS = 3000;
    // A second tap this soon was meant for the button that has just moved away.
    private static final long QUIET_MS = ViewConfiguration.getDoubleTapTimeout();

    private static LiveReply instance;

    final Context app;
    final LiveReplySteps steps = new LiveReplySteps();
    final LiveReplyVoice voice;

    /** The one the card shows, or the prompt for a new one. */
    LiveChat chat = new LiveChat();

    /** Every conversation that hasn't been closed, newest last. */
    private final List<LiveChat> chats = new ArrayList<>();

    private final Handler main = new Handler(Looper.getMainLooper());
    private final PhoneUseWatch phone;
    private final LiveCard card;
    private final LiveLine line;
    private final LiveChats list;

    /** One edit in another app at a time, and the chat it belongs to. */
    private DraftPermit draft;

    private LiveChat drafting;

    private final LiveClaim claims = new LiveClaim();
    private final LiveUndo<LiveChat> undo = new LiveUndo<>();

    /** The Phone Use question that has come up in its chat, and the one that was left to it. */
    private LiveAsk raised, claimed;

    private Covered covered;
    ReplySheetActivity sheet;

    /** Whether the prompt has just opened and still needs the keyboard. */
    boolean opening;

    boolean listening;
    private boolean locked, aside;

    /** This app's own screens that are open. A card over them would block their buttons. */
    private final Set<Activity> screens = new HashSet<>();

    /** Whether Close has asked about unsent text, so that the next tap discards it. */
    boolean closing;

    /** When the card last changed its shape for a tap. */
    private long movedAt = -QUIET_MS;

    private boolean serviceOn;

    /** The service, while Android runs it. */
    private ReplyService service;

    /** What Android was last told about the conversations. */
    private String told = "";

    private final Runnable back =
            () -> {
                aside = false;
                render();
            };
    private final Runnable undone = this::undoOver;
    private final Runnable undoing = this::takeBack;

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
        card = new LiveCard(this);
        line = new LiveLine(app, this);
        list = new LiveChats(app, this);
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
                        for (LiveChat each : List.copyOf(chats)) stop(each);
                        changed();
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
     * Opens the prompt of a new chat over the current app. The picture may be null. {@code field} is
     * what {@link DraftPermit#inspect} returned before this window appeared.
     */
    void compose(Bitmap picture, String label, String name, String field, boolean photo) {
        compose(picture, new LiveReplySource(name, label, field), photo);
    }

    void compose(Bitmap picture, LiveReplySource editor, boolean photo) {
        compose(picture, editor, photo, false);
    }

    /** For an invocation that had to look at the app first. A newer one or the lock ends it. */
    void compose(int claim, Bitmap picture, LiveReplySource editor, boolean rewrite) {
        if (claims.holds(claim)) compose(picture, editor, false, rewrite);
        else if (picture != null) picture.recycle();
    }

    /** Ends whatever still waits to open a prompt. */
    int claim() {
        return claims.take();
    }

    boolean holds(int claim) {
        return claims.holds(claim);
    }

    /** A dialog can't step aside without losing what the user typed in it. */
    boolean inDialog() {
        return sheet != null || steps.pendingSheet();
    }

    private void compose(
            Bitmap picture, LiveReplySource editor, boolean photo, boolean rewrite) {
        claim();
        main.removeCallbacks(back);
        aside = false;
        if (locked()) {
            if (picture != null) picture.recycle();
            render();
            return;
        }
        // A second invocation cannot add context to a pending or visible dialog.
        if (steps.pendingSheet() || sheet != null) {
            if (picture != null) picture.recycle();
            if (sheet != null && !steps.writing()) write();
            return;
        }
        locked = false;
        leave();
        Bitmap readable = readable(picture);
        chat = new LiveChat();
        chat.subject = new Subject<>(editor, photo ? readable : withoutCard(readable), photo);
        chat.subject.rewrite = rewrite && editor.excerpt != null;
        chat.peer = PeerSettings.selected(app);
        steps.ask();
        opening = true;
        closing = false;
        list.hide();
        changed();
        if (sheet != null || phone.active() || draft != null) return;
        if (!card.shown()) fallback();
        else {
            if (photo && readable != null) card.confirmCapture();
            new Covered().watch();
        }
    }

    /** A new prompt without a picture, from the list of chats. */
    @Override
    public void onNew() {
        compose(null, LiveReplySource.NONE, false);
    }

    /** The card turns to another chat. What it showed waits in the line, unless it is over. */
    private void leave() {
        listen(false);
        LiveChat old = chat;
        old.dropPicture();
        chat = new LiveChat();
        if (old.state == null) return;
        old.subject = null;
        // Everything in it was read, and the list of all chats still has it.
        release(old);
    }

    private void release(LiveChat old) {
        if (old == null || old == chat || !chats.contains(old)) return;
        if (undo.releases(old, old.state, old.unsent(), old == drafting)) remove(old);
    }

    private void remove(LiveChat old) {
        if (drafting == old && draft != null) {
            draft.cancel();
            draft = null;
            drafting = null;
        }
        if (undo.held() == old) undo.end();
        old.close();
        main.removeCallbacksAndMessages(old);
        old.clearContext();
        chats.remove(old);
    }

    /** Whether the first question of a conversation was refused, so there is no conversation. */
    private boolean unasked() {
        return chat.state != null && chat.state.editable() && chat.state.threadId.isEmpty();
    }

    /** The user can then choose the machine again. A refused question is still their prompt. */
    private void startOver() {
        LiveChat next = new LiveChat();
        next.peer = PeerSettings.selected(app);
        next.remote = !chat.state.local && next.peer != null;
        next.written = chat.written;
        next.subject = chat.subject;
        remove(chat);
        chat = next;
    }

    /** Whether the picture can go along. Not every linked machine accepts one. */
    boolean pictureAllowed() {
        return !chat.away()
                || chat.peer != null
                        && chat.peer.optBoolean("attachments")
                        && (chat.state == null
                                || chat.state.environmentId.equals(
                                        chat.peer.optString("environmentId")));
    }

    /**
     * Reads the link again just before sending. Returns false if it no longer is what the user saw,
     * and shows how it is now. Nothing was sent then.
     */
    private boolean sameMachine() {
        if (!chat.away()) return true;
        JSONObject shown = chat.peer;
        boolean shownAllowed = pictureAllowed();
        chat.peer = PeerSettings.selected(app);
        boolean same =
                chat.state != null
                        || shown != null
                                && chat.peer != null
                                && shown.optString("routeId").equals(chat.peer.optString("routeId"));
        if (chat.state == null && chat.peer == null) chat.remote = false;
        return same
                && LiveReplySource.sameDisclosure(
                        chat.subject != null && chat.subject.picture != null,
                        shownAllowed,
                        pictureAllowed());
    }

    /** Android may hand out a picture that only the graphics processor can read. */
    private static Bitmap readable(Bitmap picture) {
        if (picture == null || picture.getConfig() != Bitmap.Config.HARDWARE) return picture;
        Bitmap copy = picture.copy(Bitmap.Config.ARGB_8888, false);
        picture.recycle();
        return copy;
    }

    boolean onScreen() {
        return card.shown() || line.shown() || list.shown();
    }

    /**
     * Clears the screen once a gesture has its picture, and cuts the card out of that picture. Phone
     * Use doesn't trust a text field while another window covers part of its app.
     */
    Bitmap stepAside(Bitmap picture) {
        Bitmap readable = withoutCard(readable(picture));
        aside = true;
        main.removeCallbacks(back);
        main.postDelayed(back, ASIDE_MS);
        list.hide();
        fold();
        return readable;
    }

    /**
     * Android takes the picture with this card in it. It covers the bottom, so cut there. The line
     * with Undo may be at the top. It says nothing of a chat, so it may stay in the picture.
     */
    private Bitmap withoutCard(Bitmap picture) {
        int top = card.shown() ? card.top() : line.shown() && !line.overApp() ? line.top() : -1;
        if (picture == null || top < 0) return picture;
        int height = LiveReplySource.uncoveredHeight(picture.getHeight(), card.screen(), top);
        if (height == 0) {
            picture.recycle();
            return null;
        }
        Bitmap cut = Bitmap.createBitmap(picture, 0, 0, picture.getWidth(), height);
        if (cut != picture) picture.recycle();
        return cut;
    }

    /**
     * Follows a run that was started in T3 Code, when the user leaves it. It joins the line. {@code
     * message} names the run if T3 hasn't given it a turn yet.
     */
    void follow(
            String environment,
            String thread,
            String turn,
            String message,
            boolean local,
            String route) {
        if (environment.isEmpty() || thread.isEmpty()) return;
        LiveChat same = find(environment, thread, local);
        if (same != null && same.live()) return;
        if (same != null) remove(same);
        LiveChat next = new LiveChat();
        next.state = new LiveReplyState(environment, thread);
        next.state.attached(turn, message, local, route);
        next.state.reconnect();
        keep(next);
        attach(next, true);
    }

    private LiveChat find(String environment, String thread, boolean local) {
        for (LiveChat each : chats)
            if (each.state.sameConversation(environment, thread, local)) return each;
        return null;
    }

    /** Makes room by letting go of the oldest one that is over. T3 keeps all of them. */
    private void keep(LiveChat next) {
        for (int i = 0; chats.size() >= MAX_CHATS && i < chats.size(); i++)
            if (chats.get(i).state.settled()
                    && chats.get(i) != chat
                    && chats.get(i) != undo.held()
                    && chats.get(i) != drafting) remove(chats.get(i--));
        if (!chats.contains(next)) chats.add(next);
    }

    /**
     * After an update, a restart or a crash. Follows the last runs again, or gets their end, and the
     * user can go on in the same conversations. The questions were never saved here. An older reply
     * the user has already seen only comes back if they ask for it.
     */
    void restore(boolean asked) {
        // A notification tap can already be queued when a new prompt cancels the notification.
        if (!chats.isEmpty() || steps.writing() || chat.subject != null || chat.unsent()) return;
        try {
            JSONArray saved = new JSONArray(saved().getString("chats", "[]"));
            for (int i = 0; i < saved.length() && chats.size() < MAX_CHATS; i++) {
                JSONObject each = saved.getJSONObject(i);
                long age = System.currentTimeMillis() - each.optLong("at");
                if (each.optString("environment").isEmpty()
                        || each.optString("thread").isEmpty()
                        || age < 0
                        || age > RESTORE_MS
                        || !asked && each.optBoolean("over") && age > KEEP_MS) continue;
                chats.add(LiveChat.restore(each));
            }
        } catch (JSONException unreadable) {
            return;
        }
        for (LiveChat each : List.copyOf(chats)) attach(each, true);
    }

    /** Opens one of all the chats, also if nothing here followed it until now. */
    @Override
    public void onOpen(LiveChat known, QuickChat other) {
        list.hide();
        if (known == null) known = find(other.environmentId, other.threadId, true);
        if (known == null) {
            known = new LiveChat();
            known.state = new LiveReplyState(other.environmentId, other.threadId);
            known.state.attached("", "", true, "");
            known.state.title = other.title;
            known.read = other.finished;
            keep(known);
            attach(known, true);
        }
        open(known);
        // A finished one is there to be read.
        if (other != null && steps.up(true)) render();
    }

    /** Shows this chat on the card. */
    private void open(LiveChat next) {
        if (next != chat) {
            leave();
            chat = next;
        }
        if (undo.held() == next) undo.end();
        show();
    }

    private void attach(LiveChat c, boolean history) {
        c.close();
        try {
            c.stream = new ReplyStream(app, s -> onSnapshot(c, s));
            JSONObject run =
                    new JSONObject()
                            .put("environmentId", c.state.environmentId)
                            .put("threadId", c.state.threadId)
                            .put("history", history);
            // The question names the run even if T3 hadn't given it a turn yet.
            if (!c.state.turnId.isEmpty()) run.put("turnId", c.state.turnId);
            if (!c.state.messageId.isEmpty()) run.put("messageId", c.state.messageId);
            c.stream.attach(run);
            // The last connection may have ended before Stop got through.
            if (c.state.stopping()) c.stream.cancel();
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        changed();
    }

    // Asking

    private String selection() {
        String route =
                !chat.away()
                        ? ""
                        : chat.state != null ? chat.state.route : chat.peer.optString("routeId");
        return ModelPreferences.preferences(app)
                .selection(
                        chat.subject != null,
                        chat.subject != null && chat.subject.photo,
                        route,
                        chat.state == null ? "" : chat.state.selection);
    }

    /** The message field's own button, or Enter. */
    void send() {
        String text = chat.written.trim();
        if (text.isEmpty()) return;
        if (chat.about != null) {
            tell(text);
            return;
        }
        if (chat.held()) return;
        listen(false);
        // A previous run may have finished while the new prompt was open.
        // Require another tap after a change, before sending to the new conversation.
        String model = selection();
        if (chat.state != null && chat.state.settled() && !model.equals(chat.state.selection)) {
            startOver();
            steps.ask();
            chat.note = R.string.models_new_thread;
            changed();
            return;
        }
        Subject<Bitmap> about =
                Subject.forSend(chat.subject, sheet != null || steps.pendingSheet());
        LiveReplySource from = Subject.destination(chat.source, about);
        String prompt = from.prompt(text, about == null);
        if (!SendToAgentInput.messageFits(prompt)) {
            card.tooLong();
            return;
        }
        if (!sameMachine()) {
            chat.note = R.string.live_machine_changed;
            card.sayAboveKeyboard();
            render();
            return;
        }
        // Nothing late from the previous run may reach the new question.
        chat.close();
        main.removeCallbacksAndMessages(chat);
        chat.lost = 0;
        if (!pictureAllowed()) chat.dropPicture();
        String route =
                chat.state == null && chat.remote ? chat.peer.optString("routeId") : null;
        if (chat.state == null) {
            chat.state =
                    new LiveReplyState(
                            chat.remote
                                    ? chat.peer.optString("environmentId")
                                    : LiveReplyState.LOCAL,
                            "");
            chat.state.selection = model;
            if (chat.remote) {
                chat.state.machine = chat.peer.optString("label");
                chat.state.route = route;
            }
        }
        keep(chat);
        chat.peer = null;
        chat.remote = false;
        LiveReplyState.Command command =
                new LiveReplyState.Command(
                        UUID.randomUUID().toString(), UUID.randomUUID().toString(), text);
        chat.subject = null;
        chat.written = "";
        chat.note = 0;
        // An answer on its way into the previous field must not be reported for this question.
        if (draft != null) draft.cancel();
        draft = null;
        drafting = null;
        main.removeCallbacks(undone);
        release(undo.end());
        // Only now, so that a prompt the user closes again leaves the last answer where it belongs.
        // A camera photo supplies context but has no editor behind it.
        chat.source = from;
        chat.edit = Edit.INSERT;
        chat.state.sent(command);
        steps.sent();
        card.sent();
        changed();
        LiveChat asked = chat;
        new Thread(
                        () -> {
                            JSONObject out;
                            try {
                                out = request(asked.state, command, about, route, prompt);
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
            LiveChat c,
            LiveReplyState.Command command,
            Subject<Bitmap> about,
            JSONObject out) {
        if (!chats.contains(c)
                || !command.messageId.equals(c.state.messageId)
                || !c.state.running()) return;
        // A fallback can retire the command while its picture is being encoded.
        c.sentAbout = c.state.hasRequest() ? about : null;
        c.request = c.state.hasRequest() ? out : null;
        if (c.state.stopping()) {
            c.state.unsent();
            main.removeCallbacksAndMessages(c);
        } else if (c.request == null) {
            // Nothing was sent, not even without its picture.
            c.state.refuse();
            correct(c);
        } else {
            dispatch(c);
            return;
        }
        changed();
    }

    /** A refused question goes back into the field, together with its picture. */
    private void correct(LiveChat c) {
        main.removeCallbacksAndMessages(c);
        String restored = c.state.restoreQuestion(c.subject != null, c.written);
        if (restored == null) return;
        c.written = restored;
        Subject<Bitmap> about = c.sentAbout;
        JSONObject context = c.request == null ? null : c.request.optJSONObject("context");
        String jpeg = context == null ? "" : context.optString("picture");
        if (about != null && about.rewrite) {
            c.subject = about;
            return;
        }
        if (about == null) return;
        if (jpeg.isEmpty()) {
            // A new chat after a refusal must still use this shortcut's preference.
            c.subject = new Subject<>(about.from, null, about.photo);
            return;
        }
        byte[] data = Base64.decode(jpeg, Base64.NO_WRAP);
        c.subject =
                new Subject<>(
                        about.from,
                        BitmapFactory.decodeByteArray(data, 0, data.length),
                        about.photo);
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

    private void dispatch(LiveChat c) {
        c.close();
        c.stream = new ReplyStream(app, s -> onSnapshot(c, s));
        c.stream.start(c.request);
    }

    /** The button for whatever the state offers besides Reply, Stop and Close. */
    void offered() {
        if (chat.state == null || !card.shown() || locked() || steps.writing()) return;
        switch (chat.state.offer()) {
            case OPEN_CHAT:
                openChat();
                return;
            case CHECK_STATUS:
                if (chat.state.checkStatus()) {
                    chat.lost = 0;
                    attach(chat, false);
                }
                return;
            case NEW_CHAT:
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
                if (chat.request == null) return;
                chat.state.retry();
                changed();
                dispatch(chat);
                return;
            default:
                if (canUndo(chat) || canInsert(chat)) insert(chat);
        }
    }

    /** From the notification, the card or the line's chat. */
    void stop() {
        LiveChat c = steps.card() && chat.state != null ? chat : top();
        if (draft != null) {
            draft.cancel();
            LiveChat edited = drafting;
            edited.edit = edited.edit.prepared("stopped");
            if (edited.edit == Edit.CLOSED) edited.retireField();
            inserted(edited, R.string.live_insert_stopped);
            return;
        }
        if (c != null) stop(c);
    }

    private void stop(LiveChat c) {
        if (!c.live() || c.state.stopping()) return;
        c.state.stop();
        if (c.stream != null) c.stream.cancel();
        refuseStopped();
        // The agent's machine may never confirm it.
        main.postDelayed(
                () -> {
                    if (!c.state.stopping()) return;
                    c.state.stopLost();
                    changed();
                },
                c,
                STOP_MS);
        changed();
    }

    // Answering the agent

    /** What the user has to decide now, from the agent or from Phone Use, or null. */
    LiveAsk ask() {
        if (phoneAsk() != null) return phoneAsk();
        return chat.state != null && chat.state.asks() ? chat.state.ask : null;
    }

    /** What the phone asks before an action for this chat, or null. */
    private LiveAsk phoneAsk() {
        LiveAsk now = phone.ask();
        return now != null && chat(LiveReplyState.asker(states(), phone.askCall())) == chat
                ? now
                : null;
    }

    /** The chat that started a phone task with this call, or null. */
    private LiveChat using(String call) {
        return chat(LiveReplyState.owner(states(), call));
    }

    private List<LiveReplyState> states() {
        List<LiveReplyState> states = new ArrayList<>();
        for (LiveChat each : chats) states.add(each.state);
        return states;
    }

    private LiveChat chat(LiveReplyState state) {
        for (LiveChat each : chats) if (state != null && each.state == state) return each;
        return null;
    }

    /** Stop is a no to what the phone asks for this chat, on the card and on Phone Use's own bar. */
    private void refuseStopped() {
        LiveAsk now = phone.ask();
        LiveChat owner = now == null ? null : using(phone.askCall());
        if (owner != null && owner.state.stopping()) phone.answer(now, "decline", "", () -> {});
    }

    /** Whether an answer is on its way, so that the buttons have nothing to do. */
    boolean answering() {
        return phoneAsk() == null && "sending".equals(chat.state.answer);
    }

    /** Only from a tap on what {@code shown} says. {@code how} is accept, decline or answers. */
    void answer(LiveAsk shown, String how, LiveAsk.Touch touch) {
        LiveAsk now = ask();
        if (now == null || !now.same(shown) || locked()) return;
        Map<String, List<String>> answers = null;
        if (how.equals("answers") && (answers = chat.picks.complete(now)) == null) return;
        boolean forPhone = phoneAsk() != null;
        if (!forPhone && (chat.stream == null || answering())) return;
        long began = touch.began(SystemClock.uptimeMillis());
        if (!chat.guard.takes(now, touch.obscured(), began)) return;
        if (forPhone) {
            phone.answer(now, how, "", () -> {});
            changed();
            return;
        }
        String decision =
                how.equals("accept") ? how : how.equals("decline") ? now.refusal : "";
        chat.stream.answer(chat.reply(decision, answers, ""));
        chat.state.answer = "sending";
        changed();
    }

    /** Opens the field to change a message, to say what is wrong, or for an answer of one's own. */
    void explain(LiveAsk.Draft about) {
        LiveAsk now = ask();
        if (!about.fits(now) || answering()) return;
        chat.about = about;
        if (!chat.unsent() && now.editable) chat.written = now.text;
        steps.write();
        opening = true;
        changed();
    }

    /** Only to the request the field was opened for. Otherwise the text stays here, unsent. */
    private void tell(String text) {
        LiveAsk now = ask();
        LiveAsk.Draft about = chat.about;
        if (about.fits(now) && answering()) return;
        boolean forPhone = phoneAsk() != null;
        listen(false);
        if (!about.fits(now) || about.changes() && !forPhone && chat.stream == null) {
            chat.about = null;
            chat.note = R.string.live_answer_stale;
            changed();
            return;
        }
        chat.about = null;
        LiveChat told = chat;
        steps.back(true);
        card.sent();
        if (!about.changes()) {
            chat.written = "";
            chat.picks.write(about.question(), text);
        } else {
            chat.guard.spend();
            if (forPhone) {
                chat.written = "";
                phone.answer(now, "edit", text, () -> untold(told, text));
            } else {
                chat.stream.answer(chat.reply("decline", null, text));
                chat.state.answer = "sending";
            }
        }
        changed();
    }

    /** Phone Use didn't take the new text, so the user gets it back. */
    private void untold(LiveChat c, String text) {
        if (!chats.contains(c)) return;
        c.giveBack(text);
        c.note = R.string.live_answer_stale;
        changed();
    }

    // Putting the answer into the app it was asked over

    /** The field of the last question, if it was asked over this app. */
    String field(String name) {
        LiveChat c = undo.held() != null ? undo.held() : chat;
        return c.inserted != null
                        && c.inserted.equals(c.source.field)
                        && c.source.name.equals(name)
                ? c.inserted
                : null;
    }

    boolean canUndo(LiveChat c) {
        return c.edit.canUndo(c.source, c.inserted);
    }

    boolean canInsert(LiveChat c) {
        return c.edit == Edit.INSERT && c.state != null && c.source.insertText(c.state) != null;
    }

    /** The new text, if the user has to take it to the field themselves. Or null. */
    String copyInstead(LiveChat c) {
        return c.state == null || canInsert(c) || canUndo(c)
                ? null
                : c.source.fallbackText(c.state);
    }

    private void invalidateDraft() {
        if (draft != null) {
            draft.cancel();
            draft = null;
            drafting.note = R.string.live_insert_stopped;
            drafting = null;
        }
        for (LiveChat each : chats) each.retireField();
        main.removeCallbacks(undone);
        release(undo.end());
    }

    /** Only from a tap, after the user could read the text. Phone Use checks the field itself. */
    private void insert(LiveChat c) {
        Edit action = c.edit;
        String text = c.source.insertText(c.state);
        DraftPermit permit = new DraftPermit(app, c.source.field);
        draft = permit;
        drafting = c;
        changed();
        permit.prepare(
                c.source.name,
                ready -> {
                    if (draft != permit) return;
                    c.edit = action.prepared(ready);
                    if (!"ready".equals(ready)) {
                        if (c.edit == Edit.CLOSED) c.retireField();
                        if ("stopped".equals(ready)) inserted(c, R.string.live_insert_stopped);
                        else if ("stale".equals(ready)) inserted(c, R.string.live_insert_stale);
                        else
                            inserted(
                                    c,
                                    action == Edit.UNDO
                                            ? R.string.live_undo_refused
                                            : R.string.live_insert_refused);
                        return;
                    }
                    if (action == Edit.UNDO)
                        permit.undo(result -> edited(c, permit, action, result));
                    else permit.apply(text, result -> edited(c, permit, action, result));
                });
    }

    private void edited(LiveChat c, DraftPermit permit, Edit action, String result) {
        if (draft != permit) return;
        c.edit = action.completed(c.source, result);
        if ("applied".equals(result)) {
            if (action == Edit.UNDO) c.retireField();
            else c.inserted = c.source.field;
            inserted(c, action == Edit.UNDO ? R.string.live_undone : R.string.live_inserted);
        } else {
            c.retireField();
            inserted(
                    c,
                    "stale".equals(result)
                            ? R.string.live_insert_stale
                            : R.string.live_insert_unclear);
        }
    }

    /** Success leaves only a line with Undo. Anything else is said on the card. */
    private void inserted(LiveChat c, int result) {
        draft = null;
        drafting = null;
        c.note = result;
        if (canUndo(c)) {
            // Before the card turns away from it, so that it isn't closed.
            release(undo.offer(c));
            if (c == chat) leave();
            steps.minimize(true);
            main.removeCallbacks(undone);
            main.postDelayed(
                    undone,
                    app.getSystemService(AccessibilityManager.class)
                            .getRecommendedTimeoutMillis(
                                    UNDO_MS, AccessibilityManager.FLAG_CONTENT_CONTROLS));
        } else if (locked || !screens.isEmpty()) steps.fold();
        else {
            main.removeCallbacks(undone);
            LiveChat kept = undo.end();
            if (kept != c) release(kept);
            if (c != chat) {
                leave();
                chat = c;
            }
            steps.raise();
        }
        changed();
    }

    @Override
    public void onUndo() {
        LiveChat c = undo.held();
        if (c == null || !canUndo(c) || !undo.tap()) return;
        main.removeCallbacks(undone);
        // The line stays for the second tap of a double tap, which would otherwise reach the app. A
        // tap guard can't do that here: Phone Use refuses an app with another window over it.
        main.removeCallbacks(undoing);
        main.postDelayed(undoing, ViewConfiguration.getDoubleTapTimeout());
        render();
    }

    private void undoOver() {
        LivePlace.expire(
                () -> {
                    release(undo.end());
                    changed();
                },
                line::shown,
                line.shield());
    }

    private void takeBack() {
        if (!undo.tapped()) return;
        LiveChat c = undo.held();
        boolean free =
                line.shown()
                        && !list.shown()
                        && !steps.pendingSheet()
                        && !wanted()
                        && clear()
                        && !locked();
        if (!undo.starts(free && canUndo(c))) {
            undoOver();
            return;
        }
        undo.end();
        insert(c);
    }

    /** Only from Copy. Keep the text out of the system clipboard preview. */
    void copy(String text) {
        ClipData clip = ClipData.newPlainText(app.getString(R.string.live_title), text);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
        app.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
        chat.note = R.string.live_copied;
        changed();
    }

    // Snapshots

    private void onSnapshot(LiveChat c, JSONObject s) {
        if (!chats.contains(c)) return;
        boolean was = c.state.live();
        boolean refused = s.has("accepted") && !s.optBoolean("accepted", true);
        if (lost(c, s, refused) || !c.take(s, refused)) return;
        if (c.again) c.guard.again(SystemClock.uptimeMillis());
        c.again = false;
        if (c.returned) c.note = R.string.live_answer_returned;
        if (was && !c.state.live()) {
            main.removeCallbacksAndMessages(c);
            // It isn't news a second time.
            if (c.read) c.state.seen = true;
            c.read = false;
        }
        if (c.state.editable()) correct(c);
        // T3 can name the call after Phone Use has already asked.
        raise();
        changed();
    }

    /**
     * The connection to the phone's T3 service can end before the run does, for example when the
     * service restarts. That looks like a failure, so look at the run again before saying so. This
     * only watches. It never sends the question again.
     */
    private boolean lost(LiveChat c, JSONObject s, boolean refused) {
        if (!"failed".equals(s.optString("state"))) {
            if (!c.state.stopping()) c.lost = 0;
            return false;
        }
        if (!"other".equals(s.optString("reason"))
                || refused
                || !c.state.live()
                || c.state.threadId.isEmpty()
                || c.lost >= RETRY_MS.length) return false;
        LiveReplyState watched = c.state;
        ReplyStream ended = c.stream;
        c.state.reconnect();
        // A tap on the lost connection doesn't count. Until the new one has reported, the state
        // still holds the answer back.
        c.guard.again(SystemClock.uptimeMillis());
        main.postDelayed(
                () -> {
                    if (chats.contains(c) && c.state == watched && c.stream == ended && c.live())
                        attach(c, false);
                },
                RETRY_MS[c.lost++]);
        changed();
        return true;
    }

    // Phone Use

    @Override
    public void onPhoneUse(boolean active, String ended, String call) {
        // A new Phone Use task clears the controller's draft handles.
        if (active) invalidateDraft();
        // Stop on the Phone Use bar ends the whole request, but none of another chat. Without a
        // certain owner only the task itself ends, which its agent is told.
        if (!active && "stopped".equals(ended) && draft == null) {
            LiveChat owner = using(call);
            if (owner != null) stop(owner);
        }
        changed();
        if (!active && card.shown()) phone.shown();
    }

    /** Phone Use waits for the user before it sends, saves or changes something. */
    @Override
    public void onPhoneAsk() {
        // New, or still open after an answer that Phone Use didn't take.
        raised = null;
        raise();
        changed();
    }

    /** Once for each question. Until its chat is known, Phone Use asks on its own bar. */
    private void raise() {
        refuseStopped();
        LiveAsk now = phone.ask();
        if (now == null || raised != null || locked()) return;
        LiveChat owner = using(phone.askCall());
        if (owner == null) return;
        raised = now;
        if (owner != chat && !steps.writing()) {
            leave();
            chat = owner;
        }
        if (owner != chat) return;
        chat.guard.again(SystemClock.uptimeMillis());
        steps.raise();
    }

    // What the user does with the card

    void show() {
        if (chat.state == null) {
            LiveChat next = top();
            if (next == null) return;
            chat.dropPicture();
            chat = next;
        }
        claim();
        closing = false;
        locked = locked();
        steps.restore();
        changed();
    }

    /** Out of the way for another screen, or on its way into a picture. */
    void fold() {
        listen(false);
        steps.fold();
        if (chat.state == null) chat.dropPicture();
        changed();
    }

    /** The user puts it away. The conversation and any unsent text stay. */
    void minimize() {
        listen(false);
        leavePrompt();
        steps.minimize(chat.state != null);
        changed();
    }

    /** A prompt without text leaves nothing to come back to. Otherwise its picture stays. */
    private void leavePrompt() {
        chat.about = null;
        if (chat.state != null && chat.unsent()) return;
        chat.dropPicture();
        chat.subject = null;
        if (chat.state == null) chat.written = "";
    }

    /** The line was tapped. One chat opens, and several are listed first. */
    @Override
    public void onLineTap() {
        if (undo.tapped()) return;
        Runnable shield = line.shield();
        moved(
                () -> {
                    if (chats.size() == 1) open(chats.get(0));
                    else {
                        list.running(chats);
                        render();
                    }
                });
        shield.run();
    }

    @Override
    public void onLineUp() {
        if (undo.tapped()) return;
        list.all(chats);
        render();
    }

    @Override
    public void onListGone() {
        render();
    }

    /** Only for the Close button. Unsent text needs a second tap. */
    void close() {
        if (!closing && chat.unsent()) {
            closing = true;
            // A double tap has not read the question yet.
            movedAt = SystemClock.uptimeMillis();
            render();
            return;
        }
        moved(this::dismiss);
    }

    /** Whether a tap comes so soon that it was meant for what was there before. */
    boolean quiet() {
        return SystemClock.uptimeMillis() - movedAt < QUIET_MS;
    }

    /**
     * Changes the card's shape for a tap. A quick second tap must neither press a button that takes
     * the place of the first one, nor reach the app where the card was.
     */
    void moved(Runnable change) {
        Runnable shield = card.shield();
        change.run();
        movedAt = SystemClock.uptimeMillis();
        shield.run();
    }

    /** The notification has no discard prompt. Leave unsent text available on the card. */
    void dismissFromNotification() {
        for (LiveChat each : List.copyOf(chats))
            if (!each.live() && !each.unsent() && each != undo.held()) {
                if (each == chat) dismiss();
                else remove(each);
            }
        changed();
    }

    private void dismiss() {
        listen(false);
        chat.dropPicture();
        remove(chat);
        chat = new LiveChat();
        steps.fold();
        changed();
    }

    void openChat() {
        LiveChat c = chat.state != null ? chat : top();
        if (c == null || !c.state.named() || locked()) return;
        T3Activity.openThread(app, c.state.environmentId, c.state.threadId);
        // T3 shows a finished conversation from here on. Only unsent text is worth keeping.
        if (c.state.settled() && !c.unsent()) {
            if (c == chat) dismiss();
            else remove(c);
        } else fold();
    }

    void dragUp() {
        if (!steps.up(chat.state != null && !chat.state.turns.isEmpty())) return;
        closing = false;
        // Reading needs the room. A tap on the field brings the keyboard back.
        opening = false;
        card.hideKeyboard();
        render();
    }

    void dragDown() {
        closing = false;
        if (steps.full()) {
            steps.down(chat.state != null);
            render();
        } else minimize();
    }

    boolean back() {
        boolean writing = steps.writing();
        if (!steps.back(chat.state != null)) {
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

    void write() {
        if (steps.writing()) return;
        claim();
        if (unasked()) {
            startOver();
            steps.ask();
        } else {
            // This is a message to the agent, whatever the field was last open for.
            chat.about = null;
            chat.peer = PeerSettings.selected(app);
            steps.write();
        }
        opening = true;
        changed();
    }

    // Speech

    void listen(boolean on) {
        if (listening == on) return;
        listening = on;
        if (on) chat.spokenAfter = chat.written.trim();
        if (on) voice.start();
        else voice.stop();
        if (card.shown()) render();
    }

    private void heard(String text, boolean last) {
        if (!listening) return;
        if (text == null) {
            listening = false;
            chat.note = R.string.live_not_heard;
        } else {
            chat.written = chat.spokenAfter.isEmpty() ? text : chat.spokenAfter + " " + text;
            if (last) listening = false;
        }
        render();
    }

    // State shared with the service and the status bar

    boolean live() {
        for (LiveChat each : chats) if (each.live()) return true;
        return draft != null;
    }

    /** What needs the user first, then what runs, then what came last. */
    private LiveChat top() {
        return chats.isEmpty() ? null : LiveLine.sorted(chats).get(0);
    }

    void changed() {
        // First, because an ended run no longer hides the card for Phone Use.
        phone.watch(live());
        render();
        // Text arrives up to ten times a second. Only the card needs to know about that.
        StringBuilder now = new StringBuilder("" + (draft != null));
        for (LiveChat each : chats) {
            LiveReplyState s = each.state;
            now.append('\n')
                    .append(
                            String.join(
                                    " ",
                                    s.environmentId,
                                    s.threadId,
                                    s.turnId,
                                    s.messageId,
                                    "" + s.phase,
                                    s.reason,
                                    "" + s.reconnecting,
                                    "" + s.seen,
                                    "" + s.stopping()));
        }
        if (now.toString().equals(told)) return;
        told = now.toString();
        JSONArray saved = new JSONArray();
        try {
            // A new conversation has nothing to return to until T3 has named it.
            for (LiveChat each : chats) if (!each.state.threadId.isEmpty()) saved.put(each.save());
        } catch (JSONException impossible) {
            throw new IllegalStateException(impossible);
        }
        SharedPreferences.Editor store = saved().edit().clear();
        if (saved.length() > 0) store.putString("chats", saved.toString());
        store.apply();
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
        if (chats.isEmpty() && draft == null) {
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
                chats.isEmpty()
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
        LiveChat shown = top();
        LiveReplyState state = shown == null ? null : shown.state;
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
                        .setContentText(
                                chats.size() > 1
                                        ? LiveLine.summary(app, chats)
                                        : app.getString(line))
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
        } else if (chats.isEmpty() || state.live()) out.addAction(button(R.string.live_stop, ReplyService.STOP, 3));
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

    private void start(Intent intent) {
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    /** A link in an answer. The chat waits in the line while the browser is open. */
    void link(String address) {
        Uri link = Uri.parse(address);
        if (!"https".equals(link.getScheme()) && !"http".equals(link.getScheme())) return;
        minimize();
        try {
            start(new Intent(Intent.ACTION_VIEW, link).addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (android.content.ActivityNotFoundException noBrowser) {
            // The link stays in the text, where it can be copied.
        }
    }

    private boolean locked() {
        return app.getSystemService(KeyguardManager.class).isKeyguardLocked()
                || !app.getSystemService(PowerManager.class).isInteractive();
    }

    private void onLock(boolean off) {
        locked = off || locked();
        if (locked) {
            claim();
            listen(false);
            chat.dropPicture();
            chat.subject = null;
            invalidateDraft();
            list.hide();
            // It waits in the line, and never opens by itself over what comes next.
            if (steps.card()) steps.fold();
            changed();
        } else render();
    }

    /** T3 Code shows the same conversation itself, so there the card folds. */
    private final class Chat implements Application.ActivityLifecycleCallbacks {
        private void seen(Activity activity, boolean open) {
            // The camera hands its photo to the card and closes.
            if (activity instanceof CameraAskActivity || activity instanceof ReplySheetActivity)
                return;
            if (open) screens.add(activity);
            else if (!screens.remove(activity)) return;
            if (open && activity instanceof T3Activity && steps.card()) {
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

    // Windows

    boolean wanted() {
        return steps.card()
                && clear()
                && !list.shown()
                && (chat.state != null || steps.writing());
    }

    /** Whether nothing else needs the screen for itself. */
    private boolean clear() {
        return !locked
                && !aside
                && (sheet != null || screens.isEmpty())
                && draft == null
                && (!phone.active() || phoneAsk() != null);
    }

    void render() {
        if (steps.pendingSheet()) return;
        if (sheet != null && !wanted()) {
            // While the panel can still let go of it.
            chat.dropPicture();
            card.remove();
            // The dialog belongs to one invocation. Never pair its unsent text with
            // a different app's screenshot on the next gesture.
            chat.written = chat.spokenAfter = "";
            chat.subject = null;
            sheet.finish();
            sheet = null;
        }
        if (!clear()) list.hide();
        list.refresh(chats);
        boolean wanted = wanted();
        if (!wanted && !list.shown() && clear() && !chats.isEmpty())
            line.show(chats, undo.held(), undo.tapped());
        else hideLine();
        if (!wanted) {
            card.remove();
            return;
        }
        if (chat.state != null && !chat.state.running()) chat.state.seen = true;
        card.show();
        // However the question got here, Phone Use takes it off its own bar. It stays there if
        // Android hides the card.
        LiveAsk asked = phoneAsk();
        if (asked == null || asked.same(claimed) || !card.shown()) return;
        claimed = asked;
        phone.showing(asked);
    }

    /**
     * A few system screens, such as permission dialogs and the contact editor, make Android hide
     * every overlay, and it doesn't tell this app. The prompt then never gets focus. What the user
     * types would go to the screen behind it, so move only the typed prompt to a regular dialog.
     */
    private final class Covered implements Runnable {
        private final Object prompt = card.window();

        /** Focus follows the first frame, which can take over a second in a new process. */
        void watch() {
            if (covered != null) main.removeCallbacks(covered);
            covered = this;
            card.onFrame(
                    () ->
                            main.post(
                                    () -> {
                                        if (covered == this) main.postDelayed(this, COVERED_MS);
                                    }));
            main.postDelayed(this, UNDRAWN_MS);
        }

        @Override
        public void run() {
            main.removeCallbacks(this);
            if (covered != this) return;
            covered = null;
            if (card.shown() && card.window() == prompt) fallback();
        }
    }

    private void fallback() {
        if (locked() || !steps.requestSheet(card.focused())) return;
        listen(false);
        ScreenCapture.clear();
        boolean hadText = chat.subject != null && chat.subject.hasText();
        // Never carry an editor handle, selection or rewrite into the fallback.
        chat.clearContext();
        if (hadText) chat.note = R.string.live_text_left_out;
        // Keep the picture of this prompt, which the dialog shows with its Remove button, and
        // which shortcut was invoked, for its model preference.
        if (chat.subject != null) chat.subject = Subject.forSend(chat.subject, true);
        card.remove();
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

    private void hideLine() {
        undo.interrupt();
        line.hide();
    }

    private void rebuild() {
        hideLine();
        // Someone who is typing goes on typing after the rotation.
        if (card.typing() && steps.writing()) opening = true;
        card.remove();
        list.rebuild(chats);
        render();
    }
}
