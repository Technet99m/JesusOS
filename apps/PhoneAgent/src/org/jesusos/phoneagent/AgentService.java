package org.jesusos.phoneagent;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.res.Configuration;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Button;
import android.widget.TextView;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Android owns execution. Every callback, including Stop, commits on the main thread. */
public final class AgentService extends AccessibilityService {
    private static AgentService service;
    private static String result = "";
    // Separate from any task grant. Never surface another app's text in the launcher.
    private static String resultId = "", summary = "";

    private static String ended = "";

    /** Names the current or last task if a chat started it, so that only that chat ends with it. */
    private static String call = "";

    private void notifyActive() {
        Asks.changed(this);
    }

    static String shown(String id) {
        if (running() || !resultId.equals(id) || service == null || service.draft != null)
            return "stale";
        service.dismiss();
        return "shown";
    }

    private static void finishResult(String state, String message) {
        result = message;
        resultId = UUID.randomUUID().toString();
        ended = "failed";
        switch (state) {
            case "done":
            case "home":
                ended = "done";
                summary = "Task complete.";
                break;
            case "touch":
            case "stopped":
                ended = state;
                summary = "Stopped. You have control.";
                break;
            case "limit":
            case "stuck":
                ended = "stuck";
                summary = "Task incomplete.";
                break;
            case "dialog":
            case "permission":
            case "protected":
            case "overlay":
                ended = "protected";
                summary = "Task incomplete.";
                break;
            default:
                summary = "Task incomplete.";
        }
    }

    static String overview(android.os.Bundle reply) {
        reply.putBoolean("active", running());
        reply.putString("ended", running() ? "" : ended);
        reply.putString("resultId", resultId);
        reply.putString("call", call);
        reply.putString("outcome", summary);
        Asks.describe(reply);
        return running() ? "running" : "idle";
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService reader = Executors.newSingleThreadExecutor();
    private Run active;
    DraftSession draft;
    final DraftSources draftSources = new DraftSources();

    void readDraft(Runnable work) {
        reader.execute(work);
    }

    void cancelDraft() {
        if (draft != null) draft.end("stale");
    }

    void closeDraft(DraftSession session) {
        if (draft != session) return;
        draft = null;
        dismiss();
    }

    boolean showingDraft() {
        return draft != null && bar != null && bar.isAttachedToWindow() && bar.isShown();
    }

    void showDraft(DraftSession session, Runnable ready) {
        dismiss();
        draft = session;
        bar = LayoutInflater.from(this).inflate(R.layout.progress, null);
        bar.<TextView>findViewById(R.id.progress).setText("Phone Use · Editing draft");
        bar.findViewById(R.id.stop).setOnClickListener(v -> session.end("stopped"));
        View.OnTouchListener takeover =
                (v, event) -> {
                    // Only an explicit Stop can leave the same editor available for Undo.
                    int action = event.getActionMasked();
                    if (action == MotionEvent.ACTION_DOWN)
                        session.end(v.getId() == R.id.stop ? "stopped" : "stale");
                    else if (action == MotionEvent.ACTION_OUTSIDE) session.end("stale");
                    return false;
                };
        bar.setOnTouchListener(takeover);
        bar.findViewById(R.id.stop).setOnTouchListener(takeover);
        attachBar();
        bar.post(ready);
    }

    private GuestEndpoint endpoint;
    private View bar, question;
    private String returnFrom;
    // Kept between runs, because a picker can be left open by an earlier one.
    private final AppTasks tasks = new AppTasks();
    private final BroadcastReceiver screenOff =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                        stop();
                        dismiss();
                    }
                }
            };

    @Override
    public void onCreate() {
        super.onCreate();
        registerReceiver(
                screenOff, new IntentFilter(Intent.ACTION_SCREEN_OFF), RECEIVER_NOT_EXPORTED);
    }

    /** The connected service, or null. */
    static AgentService instance() {
        return service;
    }

    static boolean connected() {
        return service != null;
    }

    static boolean running() {
        return connected() && service.active != null;
    }

    static String outcome() {
        return result;
    }

    static void start(MainActivity owner, String task) {
        if (running()
                || Asks.waiting()
                || !connected()
                || !owner.hasWindowFocus()
                || !Access.enabled(owner)) return;
        // The test variants bring their own model. The built-in controller asks the assistant.
        String id = Access.builtIn(owner) ? UUID.randomUUID().toString() : null;
        service.begin(owner, task, id, "", -1);
    }

    static void startTheme(String id) {
        service.begin(null, ThemeScope.ENABLE, id, "", -1);
    }

    /**
     * Starts a task under the active Phone Use setting with the assistant still in front. Call on
     * the main thread with a fresh UUID. {@code call} names the tool call, or is empty. Returns
     * whether the task started.
     */
    static boolean startInteractive(String id, String task, String call, int window) {
        if (Looper.myLooper() != Looper.getMainLooper()
                || running()
                // A task could tap the answer to a question that is open now.
                || Asks.waiting()
                || !connected()
                || !uuid(id)
                || task == null
                || task.isBlank()
                || task.length() > 2000
                || !Access.enabled(service)
                || window < 0
                || InteractiveConsent.chatWindow(service) != window) return false;
        service.begin(null, task, id, call, window);
        return running() && id.equals(service.active.requestId);
    }

    /** Ends only the manual task with this ID. The message is shown as it is. */
    static void manualFailed(String id, String message) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            new Handler(Looper.getMainLooper()).post(() -> manualFailed(id, message));
            return;
        }
        if (id != null && running() && id.equals(service.active.manualId))
            service.active.end("unavailable", message);
    }

    private static boolean uuid(String id) {
        try {
            return id != null && UUID.fromString(id).toString().equals(id);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private void begin(
            MainActivity owner, String task, String id, String call, int chatWindow) {
        draftSources.clear();
        cancelDraft();
        dismiss();
        Run run = new Run(owner, task, id, chatWindow);
        active = run;
        AgentService.call = call;
        Decisions.begin(id);
        notifyActive();
        try {
            run.begin();
            if (run.manualId != null) ManualRun.start(this, run.manualId, run.theme);
        } catch (RuntimeException unavailable) {
            active = null;
            if (run.manualId != null) ManualRun.cancel(run.manualId);
            Decisions.clear("unavailable");
            finishResult("unavailable", "Could not show Phone Use controls.");
            notifyActive();
            dismiss();
        }
        if (owner != null) owner.refresh();
    }

    static void cancelTheme(String id) {
        if (running() && id.equals(service.active.requestId)) stop();
    }

    static void leftStart(MainActivity activity) {
        if (running() && service.active.owner == activity) stop();
    }

    static void stop() {
        if (connected()) {
            service.draftSources.clear();
            service.cancelDraft();
        }
        if (running()) service.active.end("stopped", "Stopped. You have control.");
    }

    @Override
    protected void onServiceConnected() {
        service = this;
        if (endpoint == null) endpoint = new GuestEndpoint(this);
    }

    @Override
    public void onInterrupt() {
        cancelDraft();
        if (active != null) active.end("interrupted", "Android interrupted Phone Use.");
    }

    @Override
    public void onDestroy() {
        if (service == this) {
            stop();
            Asks.barGone();
            hideQuestion();
            service = null;
        }
        unregisterReceiver(screenOff);
        dismiss();
        reader.shutdownNow();
        if (endpoint != null) endpoint.close();
        super.onDestroy();
    }

    @Override
    protected boolean onKeyEvent(KeyEvent event) {
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            cancelDraft();
            if (active == null) dismiss();
            // The user may be typing an answer on the card.
            else if (!active.asking) stop();
        }
        return false;
    }

    @Override
    public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        cancelDraft();
        // An interactive display change invalidates pending input. The next decision
        // must still match the focused window, rotation, bounds and visible controls.
        if (active != null && active.interactive) {
            active.displayChanged = true;
            return;
        }
        if (active != null && !active.expectedNightChange(config))
            active.end("configuration", "Display changed. Stopped.");
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        Run run = active;
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOWS_CHANGED) return;
        if (draft != null && draft.boundToWindow() && !focused(draft.app)) cancelDraft();
        // The card takes the focus while it asks. The screen is read again after the answer.
        if (run != null && run.asking) return;
        if (run == null) {
            if (returnFrom != null && !focused(returnFrom)) dismiss();
            return;
        }
        if (run.interactive && run.target == null && !run.assistantFocused()) {
            // Allow brief focus transitions during a window update.
            // Android also needs time to find the app that the card hid.
            main.postDelayed(run::requireAssistant, run.chat.card ? 1000 : 300);
            return;
        }
        if (run.bound == null) return;
        for (AccessibilityWindowInfo window : getWindows()) {
            if (window.isFocused() && window.getId() != run.bound.windowId) {
                run.end("stale", "Window changed. No further actions.");
                return;
            }
        }
    }

    /** Asks on this service's own bar, when no card of the assistant can. */
    static boolean showAsk(AskFirst.Ask ask, java.util.function.Consumer<String> answer) {
        if (!connected() || service.question != null) return false;
        // Somebody else may hold a locked phone.
        if (service.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked())
            return false;
        return service.showQuestion(ask, answer);
    }

    static void hideAsk() {
        if (connected()) service.hideQuestion();
    }

    private boolean showQuestion(AskFirst.Ask ask, java.util.function.Consumer<String> answer) {
        View view = LayoutInflater.from(this).inflate(R.layout.ask, null);
        view.<TextView>findViewById(R.id.ask_title)
                .setText(ask.title.isEmpty() ? getString(question(ask.kind)) : ask.title);
        TextView text = view.findViewById(R.id.ask_text);
        text.setText(
                ask.cut
                        ? getString(R.string.ask_cut)
                        : ask.app.isEmpty() ? ask.text : ask.text + "\n\n" + ask.app);
        text.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        Button allow = view.findViewById(R.id.ask_allow);
        allow.setText(
                ask.kind.equals(AskFirst.MESSAGE)
                        ? R.string.ask_send
                        : ask.kind.equals(AskFirst.CALENDAR)
                                ? R.string.ask_save
                                : R.string.ask_allow);
        allow.setVisibility(ask.cut ? View.GONE : View.VISIBLE);
        // A tap that was on its way to the app must not answer.
        allow.setEnabled(false);
        allow.postDelayed(() -> allow.setEnabled(true), 800);
        // Another app's window may hide what it says.
        allow.setFilterTouchesWhenObscured(true);
        allow.setOnTouchListener(
                (v, event) ->
                        (event.getFlags() & MotionEvent.FLAG_WINDOW_IS_PARTIALLY_OBSCURED) != 0);
        allow.setOnClickListener(v -> answer.accept(Asks.ACCEPT));
        view.findViewById(R.id.ask_skip).setOnClickListener(v -> answer.accept(Asks.DECLINE));
        try {
            attach(view);
        } catch (RuntimeException refused) {
            return false;
        }
        question = view;
        return true;
    }

    private static int question(String kind) {
        switch (kind) {
            case AskFirst.MESSAGE:
                return R.string.ask_message;
            case AskFirst.CALENDAR:
                return R.string.ask_calendar;
            case AskFirst.SETTINGS:
                return R.string.ask_settings;
            case AskFirst.CALL:
                return R.string.ask_call;
            case AskFirst.BUY:
                return R.string.ask_buy;
            case AskFirst.DELETE:
                return R.string.ask_delete;
            case AskFirst.FINAL:
                return R.string.ask_final;
            case AskFirst.APP:
                return R.string.ask_app;
            case AskFirst.ACCESS:
                return R.string.ask_access;
            case AskFirst.ACCOUNT:
                return R.string.ask_account;
            case AskFirst.PAIR:
                return R.string.ask_pair;
            case AskFirst.UNCLEAR:
                return R.string.ask_unclear;
            default:
                return R.string.ask_other;
        }
    }

    private void hideQuestion() {
        if (question == null) return;
        try {
            getSystemService(WindowManager.class).removeViewImmediate(question);
        } catch (IllegalArgumentException absent) {
            // Android has removed it already.
        }
        question = null;
    }

    private boolean focused(String app) {
        for (AccessibilityWindowInfo window : getWindows()) {
            if (!window.isFocused()) continue;
            if (!window.isActive() || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION)
                return false;
            AccessibilityNodeInfo root = window.getRoot();
            return root != null && app.equals(root.getPackageName());
        }
        return false;
    }

    // The model has no action for this. Only a fresh tap on the finished bar may
    // bring the existing task forward. Never accept a destination or task data.
    private void offerChat(View finished, String app) {
        if (!focused(app) || !Access.enabled(this)) return;
        returnFrom = app;
        Button chat = finished.findViewById(R.id.chat);
        chat.setEnabled(false);
        chat.setVisibility(View.VISIBLE);
        chat.postDelayed(() -> chat.setEnabled(true), 800);
        chat.setOnClickListener(
                v -> {
                    if (active != null || bar != finished || !app.equals(returnFrom)) return;
                    boolean allowed = Access.enabled(this) && focused(app);
                    dismiss();
                    if (!allowed) return;
                    try {
                        startActivity(
                                new Intent(Intent.ACTION_MAIN)
                                        .setClassName(
                                                Access.ASSISTANT, Access.ASSISTANT + ".T3Activity")
                                        .addCategory(Intent.CATEGORY_LAUNCHER)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (RuntimeException unavailable) {
                        android.widget.Toast.makeText(
                                        this,
                                        "Could not open the conversation.",
                                        android.widget.Toast.LENGTH_SHORT)
                                .show();
                    }
                });
    }

    private void attachBar() {
        attach(bar);
    }

    private void attach(View view) {
        LayoutParams p =
                new LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT,
                        LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        LayoutParams.FLAG_NOT_FOCUSABLE
                                | LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                                | LayoutParams.FLAG_KEEP_SCREEN_ON
                                | LayoutParams.FLAG_SECURE,
                        PixelFormat.TRANSLUCENT);
        // A tap at the navigation edge can also start the Recents gesture,
        // bringing the previous task straight back over the chat.
        p.setFitInsetsTypes(
                WindowInsets.Type.systemBars()
                        | WindowInsets.Type.displayCutout()
                        | WindowInsets.Type.mandatorySystemGestures());
        p.gravity = Gravity.BOTTOM;
        // A hidden gesture bar can report zero insets while Recents still listens.
        p.y = Math.round(32 * getResources().getDisplayMetrics().density);
        p.setTitle("Phone Use");
        getSystemService(WindowManager.class).addView(view, p);
    }

    private void dismiss() {
        returnFrom = null;
        if (bar != null) {
            try {
                getSystemService(WindowManager.class).removeViewImmediate(bar);
            } catch (IllegalArgumentException absent) {
                // addView failed before Android registered the overlay.
            }
            bar = null;
        }
    }

    private final class Run {
        private static final long LIMIT_MS = 300000;
        // Time that the user needs for an answer doesn't count.
        private long deadline = SystemClock.elapsedRealtime() + LIMIT_MS;
        private boolean asking;
        private long askedAt;
        private final Permit permit = new Permit();
        private final String task;
        private final Map<String, String> apps;
        // Only a task the assistant started through TaskProvider is in its log.
        private final String requestId, manualId;
        private final boolean theme, desired, interactive;
        private final ChatHold chat;
        private final GeneralTask general;
        private boolean switchSent;
        private Configuration beforeToggle;
        private MainActivity owner;
        private String target, previousRevision, previousImage;
        private String last = "", typed = "";
        private boolean gesture;
        private long clickAt;
        private boolean inputConfirmed;
        private int steps, failures;
        private final ProgressGuard retries = new ProgressGuard();
        private Observation bound;
        // The last app opened with launch, and the task that was in front before.
        private String launched;
        private int launchedFrom = AppTasks.NONE;
        private boolean displayChanged;
        private TextView progress;
        private Button stop;

        Run(MainActivity owner, String task, String id, int chatWindow) {
            requestId = owner == null ? id : null;
            manualId = owner == null ? null : id;
            interactive = chatWindow >= 0;
            List<AccessibilityWindowInfo> windows = interactive ? getWindows() : List.of();
            chat =
                    new ChatHold(
                            chatWindow,
                            interactive && QuickChatCard.window(windows) == chatWindow,
                            QuickChatCard.app(windows));
            general = interactive ? null : new GeneralTask(task);
            desired = ThemeScope.ENABLE.equals(task);
            boolean lab = (getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0;
            theme = !interactive && (desired || (lab && ThemeScope.RESTORE.equals(task)));
            apps =
                    interactive
                            ? AppCatalog.chat(AgentService.this)
                            : theme
                                    ? Map.of(ThemeScope.PACKAGE, "Settings")
                                    : Access.apps(AgentService.this);
            this.owner = owner;
            this.task = task;
        }

        /** Phone Practice, Test Parcel, Calculator and the theme keep their own stricter rules. */
        private boolean ordinary() {
            return !theme
                    && target != null
                    && !Access.PRACTICE.equals(target)
                    && !Access.PARCEL.equals(target)
                    && !Access.CALCULATOR.equals(target);
        }

        private boolean assistantFocused() {
            return interactive
                    ? chat.holds(
                            InteractiveConsent.chatWindow(AgentService.this),
                            QuickChatCard.app(getWindows()))
                    : focused(Access.ASSISTANT);
        }

        private void requireAssistant() {
            if (active == this && target == null && !assistantFocused())
                end("stale", "Window changed. No further actions.");
        }

        private boolean expectedNightChange(Configuration config) {
            if (beforeToggle == null || ThemeScope.dark(config) != desired) return false;
            Configuration expected = new Configuration(beforeToggle);
            expected.uiMode =
                    (expected.uiMode & ~Configuration.UI_MODE_NIGHT_MASK)
                            | (config.uiMode & Configuration.UI_MODE_NIGHT_MASK);
            if (expected.diff(config) != 0) return false;
            beforeToggle = null;
            return true;
        }

        void begin() {
            bar = LayoutInflater.from(AgentService.this).inflate(R.layout.progress, null);
            progress = bar.findViewById(R.id.progress);
            stop = bar.findViewById(R.id.stop);
            stop.setOnClickListener(v -> stop());
            stop.setOnTouchListener(
                    (v, event) -> {
                        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) stop();
                        return true;
                    });
            bar.setOnTouchListener(
                    (v, e) -> {
                        if (asking) return false;
                        if (e.getActionMasked() == MotionEvent.ACTION_OUTSIDE
                                || e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                            // MotionEventInjector uses a virtual touchscreen (-1) for our own
                            // gesture.
                            // AccessibilityInteractionController also notifies overlays of a
                            // semantic click with a device-zero, unknown-tool OUTSIDE event.
                            boolean ownClick =
                                    e.getActionMasked() == MotionEvent.ACTION_OUTSIDE
                                            && e.getDeviceId() == 0
                                            && e.getToolType(0) == MotionEvent.TOOL_TYPE_UNKNOWN
                                            && clickAt != 0
                                            && e.getEventTime() >= clickAt
                                            && e.getEventTime() - clickAt < 500;
                            if (ownClick) clickAt = 0;
                            if (active == this && !ownClick && !(gesture && e.getDeviceId() == -1))
                                end("touch", "You have control.");
                            else if (active == null
                                    && e.getActionMasked() == MotionEvent.ACTION_OUTSIDE) dismiss();
                        }
                        return false;
                    });
            attachBar();
            main.postDelayed(this::limit, LIMIT_MS);
            progress.setText(theme ? task : "Phone Use · Choosing an app");
            bar.post(
                    () -> {
                        if (live()) ask(null, "");
                    });
        }

        private void limit() {
            if (active != this) return;
            // Asks has its own limit.
            long left = asking ? 1000 : deadline - SystemClock.elapsedRealtime();
            if (left > 0) main.postDelayed(this::limit, left);
            else end("timeout", "Time limit reached.");
        }

        private boolean live() {
            if (active != this || asking) return false;
            if (SystemClock.elapsedRealtime() >= deadline
                    || !Access.enabled(AgentService.this)
                    || bar == null
                    || !bar.isAttachedToWindow()
                    || !bar.isShown()
                    || (owner != null && !owner.hasWindowFocus())
                    || (target != null
                            && !(theme
                                    ? ThemeScope.launch(AgentService.this) != null
                                    : interactive
                                            ? AppCatalog.chatLaunch(AgentService.this, target)
                                                    != null
                                            : Access.launch(AgentService.this, target) != null))) {
                end("unavailable", "Phone Use paused. Check the screen and start again.");
                return false;
            }
            return true;
        }

        void end(String state, String message) {
            if (active != this) return;
            active = null;
            if (asking) {
                asking = false;
                Asks.drop();
                bar.setVisibility(View.VISIBLE);
            }
            bound = null;
            previousImage = null;
            Decisions.clear(state);
            if (manualId != null) ManualRun.cancel(manualId);
            if (requestId != null && !interactive)
                TaskProvider.finish(
                        AgentService.this,
                        requestId,
                        "done".equals(state)
                                ? "success"
                                : ("stopped".equals(state) || "touch".equals(state)
                                        ? "cancelled"
                                        : "failed"));
            finishResult(state, message);
            notifyActive();
            if (owner != null) owner.refresh();
            owner = null;
            // Keep app data out of the overlay once control has returned to the user.
            progress.setText(interactive && "done".equals(state) ? "Task complete" : message);
            stop.setOnTouchListener(null);
            stop.setText("Close");
            stop.setOnClickListener(v -> dismiss());
            View finished = bar;
            if (interactive && target != null && !"touch".equals(state) && !"home".equals(state))
                offerChat(finished, target);
            int timeout =
                    getSystemService(AccessibilityManager.class)
                            .getRecommendedTimeoutMillis(
                                    returnFrom == null ? 9000 : 15000,
                                    AccessibilityManager.FLAG_CONTENT_TEXT
                                            | AccessibilityManager.FLAG_CONTENT_CONTROLS);
            main.postDelayed(
                    () -> {
                        if (bar == finished) dismiss();
                    },
                    timeout);
        }

        private void read(BiConsumer<Observation, String> callback) {
            read(callback, interactive ? SystemClock.elapsedRealtime() + 2000 : 0);
        }

        /**
         * Reads after an action. An ordinary app may still be opening, saving or showing a toast,
         * so wait until two reads agree, or take the latest if the screen never rests.
         */
        private void next() {
            if (interactive || ordinary()) settled(null, SystemClock.elapsedRealtime() + 6000);
            else read(this::ask);
        }

        private void settled(String revision, long until) {
            read(
                    (now, png) -> {
                        if (now.revision.equals(revision) || SystemClock.elapsedRealtime() >= until)
                            ask(now, png);
                        else main.postDelayed(() -> settled(now.revision, until), 500);
                    },
                    until);
        }

        // Only reading is retried, never an action.
        private void retry(
                BiConsumer<Observation, String> callback, long until, String state, String why) {
            if (SystemClock.elapsedRealtime() >= until) end(state, why);
            else main.postDelayed(() -> read(callback, until), 700);
        }

        private void read(BiConsumer<Observation, String> callback, long until) {
            if (!live()) return;
            // Only a dispatched action may hand off to a different allowed app. A decision
            // remains bound to its original window until it has been consumed.
            // A launch must show that app, or a picker seen earlier in that app's own task.
            boolean launching = interactive && bound == null && last.equals("launch");
            String expected = launching ? launched : target;
            boolean transition = interactive && bound == null && !launching;
            int from = launchedFrom;
            reader.execute(
                    () -> {
                        try {
                            Observation screen =
                                    Observation.read(
                                            AgentService.this,
                                            expected,
                                            interactive ? apps.keySet() : null,
                                            transition,
                                            launching ? tasks : null,
                                            from);
                            main.post(
                                    () -> {
                                        if (!live()) return;
                                        screen.capture(
                                                AgentService.this,
                                                png -> {
                                                    if (!live()) return;
                                                    if (bound != null
                                                            && (screen.windowId != bound.windowId
                                                                    || !screen.packageName.equals(
                                                                            bound.packageName))) {
                                                        end(
                                                                "stale",
                                                                "The original window is no longer"
                                                                        + " in front.");
                                                        return;
                                                    }
                                                    if (png == null)
                                                        retry(
                                                                callback,
                                                                until,
                                                                "protected",
                                                                "Window protected or changed."
                                                                        + " Stopped.");
                                                    else {
                                                        target = screen.packageName;
                                                        if (launching
                                                                && target.equals(expected)
                                                                && screen.taskId != launchedFrom)
                                                            tasks.opened(expected, screen.taskId);
                                                        else if (transition)
                                                            tasks.handedOff(target, screen.taskId);
                                                        if (live()) callback.accept(screen, png);
                                                    }
                                                });
                                    });
                        } catch (IllegalStateException unsafe) {
                            String state =
                                    unsafe instanceof Observation.Blocked
                                            ? ((Observation.Blocked) unsafe).state
                                            : "window";
                            main.post(() -> retry(callback, until, state, unsafe.getMessage()));
                        }
                    });
        }

        private void ask(Observation screen, String png) {
            if (screen != null && previousRevision != null) {
                boolean changed =
                        !screen.revision.equals(previousRevision) || !png.equals(previousImage);
                if (!interactive
                        && "type".equals(last)
                        && !(ordinary() ? screen.entered(typed) : visible(screen, typed, true))) {
                    end("unverified", "Could not verify the text.");
                    return;
                }
                failures = changed ? 0 : failures + 1;
                if (interactive && retries.exhausted(last, changed)) {
                    end("stuck", "The screen isn't responding consistently. Please take over.");
                    return;
                }
                if (!interactive && failures >= 2) {
                    end("stuck", "No progress after two attempts.");
                    return;
                }
            }
            if (steps >= (interactive ? 96 : ordinary() ? 24 : 16)) {
                end("limit", "Step limit reached.");
                return;
            }
            bound = screen;
            displayChanged = false;
            previousRevision = screen == null ? null : screen.revision;
            previousImage = png;
            if (screen != null)
                progress.setText(
                        "Step "
                                + steps
                                + " · "
                                + describe(last)
                                + (failures == 0 ? " · Checking" : " · No change"));
            try {
                JSONObject payload =
                        new JSONObject()
                                .put("task", task)
                                .put(
                                        "apps",
                                        new JSONObject(
                                                interactive || target == null
                                                        ? apps
                                                        : Map.of(target, apps.get(target))))
                                .put("step", ++steps)
                                .put("last", resumed(screen) ? "resumed" : last)
                                .put("unchanged", failures > 0)
                                .put("screen", screen == null ? JSONObject.NULL : screen.screen)
                                .put("png", theme ? "" : png);
                Decisions.offer(payload, this::reply);
            } catch (JSONException e) {
                end("invalid", "Could not prepare the observation.");
            }
        }

        /** Whether the launched app came back with another app's picker in front. */
        private boolean resumed(Observation screen) {
            return interactive
                    && screen != null
                    && last.equals("launch")
                    && !screen.packageName.equals(launched);
        }

        private void reply(JSONObject decision) {
            if (!live()) return;
            if (decision == null) {
                end("offline", "Model unavailable. Stopped.");
                return;
            }
            String action = decision.optString("action");
            if ("stop".equals(action)) {
                end("declined", "Could not safely complete this task.");
                return;
            }
            if (target == null) {
                launch(decision, action);
                return;
            }
            if (interactive && "wait".equals(action) && decision.length() == 1) {
                // Waiting never dispatched input. It must not authorize an app handoff.
                last = action;
                settle();
                return;
            }
            act(decision, action);
        }

        private void act(JSONObject decision, String action) {
            read(
                    (now, png) -> {
                        // A result is checked on this fresh read, so a running clock may differ.
                        boolean result = (interactive || ordinary()) && "done".equals(action);
                        if (bound == null
                                || now.windowId != bound.windowId
                                || !now.packageName.equals(bound.packageName)) {
                            end("stale", "Screen changed. No further actions.");
                            return;
                        }
                        if (displayChanged
                                || (!result && !now.revision.equals(bound.revision))
                                || (isGesture(action)
                                        && !png.equals(previousImage)
                                        && (!interactive
                                                || !now.matchesGesture(bound, decision)))) {
                            if (interactive) {
                                // Dynamic sites change during inference. Show the new state without
                                // ever applying the stale action to it.
                                last = "changed";
                                ask(now, png);
                            } else end("stale", "Screen changed. No further actions.");
                            return;
                        }
                        if (!now.focused()) {
                            end("stale", "Window changed.");
                            return;
                        }
                        if (held(now, decision, action)) return;
                        try {
                            apply(now, decision, action);
                        } catch (JSONException | RuntimeException rejected) {
                            invalid();
                        }
                    });
        }

        /** Waits for the user if this action needs their OK. */
        private boolean held(Observation now, JSONObject decision, String action) {
            if (theme || !interactive && !ordinary() && now.calculator == null) return false;
            AskFirst.Ask ask =
                    AskFirst.of(
                            now.screen,
                            Asks.app(AgentService.this, target, apps.get(target)),
                            decision,
                            now.missed(),
                            now.calculator);
            String place = ask == null ? "" : now.around(ask.field);
            if (permit.take(ask, decision, place, SystemClock.elapsedRealtime())) return false;
            if (!interactive) {
                // A task without a chat has nowhere to ask.
                end("declined", "This step needs you. Stopped.");
                return true;
            }
            boolean editable = ask.kind.equals(AskFirst.MESSAGE) && ask.field >= 0;
            asking = true;
            askedAt = SystemClock.elapsedRealtime();
            if (!Asks.open(
                    AgentService.this,
                    ask,
                    editable,
                    call,
                    (how, text) -> answered(now, ask, decision, action, how, text))) {
                asking = false;
                end("unavailable", "Another question is open. Stopped.");
                return true;
            }
            // Its touches and its place belong to the card now.
            bar.setVisibility(View.GONE);
            Decisions.waiting(true);
            return true;
        }

        private void answered(
                Observation now,
                AskFirst.Ask ask,
                JSONObject decision,
                String action,
                String how,
                String text) {
            if (active != this || !asking) return;
            long spent = SystemClock.elapsedRealtime() - askedAt;
            deadline += spent;
            bar.setVisibility(View.VISIBLE);
            Decisions.waiting(false);
            // The card closes, and the app gets its focus back.
            main.postDelayed(
                    () -> {
                        if (active != this || !asking) return;
                        asking = false;
                        long time = SystemClock.elapsedRealtime();
                        switch (how) {
                            case Asks.ACCEPT:
                                permit.accept(ask, decision, now.around(ask.field), time);
                                // Reads the screen again and acts only if it is still the same.
                                act(decision, action);
                                break;
                            case Asks.EDIT:
                                permit.edit(ask, text, now.around(ask.field), time);
                                last = "edited";
                                previousRevision = null;
                                typed = text;
                                replace(now, ask.field, text);
                                break;
                            case Asks.DECLINE:
                                last = "refused";
                                previousRevision = null;
                                next();
                                break;
                            default:
                                end("unanswered", "Nobody answered. Nothing was sent or changed.");
                        }
                    },
                    700);
        }

        /**
         * Puts the user's own wording in the field. The model then sends it, without a question if
         * nothing else has changed.
         */
        private void replace(Observation now, int field, String text) {
            if (!live()) return;
            reader.execute(
                    () -> {
                        BooleanSupplier commit = now.prepare("type", field, text, -1, -1);
                        main.post(
                                () -> {
                                    if (!live()) return;
                                    bound = null;
                                    boolean done = false;
                                    try {
                                        done = commit != null && commit.getAsBoolean();
                                    } catch (RuntimeException denied) {
                                        // The next observation shows what the field has.
                                    }
                                    if (!done) {
                                        permit.drop();
                                        last = "changed";
                                    }
                                    settle();
                                });
                    });
        }

        private void launch(JSONObject decision, String action) {
            String app = decision.optString("app");
            if (!"launch".equals(action) || decision.length() != 2 || !apps.containsKey(app)) {
                invalid();
                return;
            }
            Intent launch =
                    theme
                            ? ThemeScope.launch(AgentService.this)
                            : interactive
                                    ? AppCatalog.chatLaunch(AgentService.this, app)
                                    : Access.launch(AgentService.this, app);
            if (launch == null
                    || (!(theme || interactive && ThemeScope.PACKAGE.equals(app))
                            && (launch.getComponent() == null
                                    || !app.equals(launch.getComponent().getPackageName())))) {
                invalid();
                return;
            }
            if (requestId != null && target == null && !assistantFocused()) {
                end("stale", "Window changed. No further actions.");
                return;
            }
            progress.setText("Opening " + apps.get(app));
            launched = app;
            launchedFrom = bound == null ? AppTasks.NONE : bound.taskId;
            bound = null;
            // Compare the result with the last observation. Opening a different window resets
            // the retry budget, but relaunching an unchanged picker must still count.
            target = app;
            MainActivity start = owner;
            owner = null;
            last = "launch";
            try {
                if (start != null) start.startActivity(launch);
                else startActivity(launch);
                main.postDelayed(this::next, 1400);
            } catch (RuntimeException failed) {
                end("window", "Could not open the app.");
            }
        }

        // For Phone Practice. If the request names a destination code, never
        // type on a near-match or a different detail page.
        private boolean destinationMatches(Observation now) {
            Matcher number = Pattern.compile("(?i)\\bcode\\s*[:#]?\\s*([0-9]{5})\\b").matcher(task);
            while (number.find()) if (!now.shows("code", number.group(1))) return false;
            return true;
        }

        private boolean visible(Observation now, String value, boolean editable) {
            if (value.isBlank()) return false;
            JSONArray nodes = now.screen.optJSONArray("nodes");
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject node = nodes.optJSONObject(i);
                if (editable && !node.optString("state").contains("\"editable\"")) continue;
                if (value.equals(node.optString("text"))
                        || (!editable && value.equals(node.optString("label")))) return true;
            }
            return false;
        }

        private void apply(Observation now, JSONObject d, String action) throws JSONException {
            if (!live()) return;
            last = action;
            progress.setText("Step " + steps + " · " + describe(action));
            if (theme) {
                if ("done".equals(action)) {
                    if (d.length() == 2
                            && ThemeScope.LABEL.equals(d.opt("evidence"))
                            && now.themeVisible(desired)
                            && ThemeScope.dark(getResources().getConfiguration()) == desired)
                        end("done", desired ? "Dark theme is on." : "Dark theme is off.");
                    else end("unverified", "Could not verify dark theme.");
                    return;
                }
                if (!ThemeScope.permits(
                        now.control(d.optInt("node", -1)), action, desired, switchSent)) {
                    invalid();
                    return;
                }
            }
            switch (action) {
                case "launch":
                    if (interactive) launch(d, action);
                    else invalid();
                    return;
                case "done":
                    String evidence = d.getString("evidence");
                    if (interactive) {
                        if (d.length() != 2 || evidence.isBlank() || evidence.length() > 500)
                            invalid();
                        else end("done", "Task complete");
                        return;
                    }
                    if (ordinary()) {
                        if (d.length() == 2
                                && evidence.length() <= 160
                                && general.verified(now.screen, evidence))
                            end("done", "On screen · " + evidence);
                        else end("unverified", "Could not verify the result.");
                        return;
                    }
                    if (d.length() != 2
                            || evidence.length() > 160
                            || !visible(now, evidence, false)
                            || (Access.CALCULATOR.equals(target)
                                    && (!inputConfirmed
                                            || !(now.shows("result", evidence)
                                                    || now.shows("formula", evidence))))
                            || (!typed.isEmpty()
                                    && (!typed.equals(evidence)
                                            || !destinationMatches(now)
                                            || !now.shows("note", typed)))) {
                        end("unverified", "Could not verify the result.");
                    } else end("done", "On screen · " + evidence);
                    return;
                case "home":
                    bound = null;
                    if (d.length() != 1 || !performGlobalAction(GLOBAL_ACTION_HOME)) {
                        invalid();
                        return;
                    }
                    main.postDelayed(() -> verifyHome(), 1100);
                    return;
                case "back":
                    bound = null;
                    if (d.length() != 1 || !performGlobalAction(GLOBAL_ACTION_BACK)) {
                        invalid();
                        return;
                    }
                    break;
                case "longPressAt":
                    if (!interactive) {
                        invalid();
                        return;
                    }
                    gesture(now, d);
                    return;
                case "tapAt":
                case "swipe":
                    gesture(now, d);
                    return;
                case "select":
                case "insert":
                case "imeEnter":
                case "type":
                case "scrollDown":
                case "scrollUp":
                case "tap":
                case "longPress":
                    boolean selection = action.equals("select");
                    boolean entry = action.equals("type") || action.equals("insert");
                    if ((!interactive
                                    && (selection
                                            || action.equals("insert")
                                            || action.equals("imeEnter")))
                            || d.length() != (selection ? 4 : entry ? 3 : 2)
                            || !(d.opt("node") instanceof Integer)
                            || (selection
                                    && (!(d.opt("start") instanceof Integer)
                                            || !(d.opt("end") instanceof Integer)))) {
                        invalid();
                        return;
                    }
                    if (entry) {
                        if (!(d.opt("text") instanceof String)) {
                            invalid();
                            return;
                        }
                        typed = d.getString("text");
                        if (interactive
                                ? typed.length() > 2000 || !Fields.input(typed)
                                : typed.isBlank()
                                        || typed.length() > 160
                                        || (!ordinary()
                                                && (!task.contains(typed)
                                                        || !destinationMatches(now)
                                                        || !Access.PRACTICE.equals(target)))) {
                            invalid();
                            return;
                        }
                    }
                    if (now.underShortcut(d.getInt("node"))) {
                        end(
                                "covered",
                                "Move the accessibility shortcut away from the control and retry.");
                        return;
                    }
                    if (!interactive
                            && ordinary()
                            && !general.permits(now.screen, d.getInt("node"), action, typed)) {
                        end("declined", "This step needs you. Stopped.");
                        return;
                    }
                    prepare(now, action, d.getInt("node"), d);
                    return;
                default:
                    invalid();
                    return;
            }
            settle();
        }

        private void prepare(Observation now, String action, int node, JSONObject d) {
            reader.execute(
                    () -> {
                        BooleanSupplier commit =
                                now.prepare(
                                        action,
                                        node,
                                        typed,
                                        d.optInt("start", -1),
                                        d.optInt("end", -1));
                        main.post(() -> commit(now, action, node, commit));
                    });
        }

        private void commit(
                Observation now, String action, int nodeForCommit, BooleanSupplier commit) {
            if (!live()) return;
            if (interactive && (commit == null || displayChanged)) {
                last = "changed";
                next();
                return;
            }
            if (commit == null || !now.focused()) {
                end("stale", "Screen changed. No further actions.");
                return;
            }
            if (theme && "switch".equals(now.control(nodeForCommit).optString("role"))) {
                beforeToggle = new Configuration(getResources().getConfiguration());
                if (switchSent || ThemeScope.dark(beforeToggle) == desired) {
                    invalid();
                    return;
                }
                switchSent = true;
            }
            bound = null;
            if (action.equals("tap") || action.equals("longPress"))
                clickAt = SystemClock.uptimeMillis();
            try {
                if (!commit.getAsBoolean()) {
                    end("unverified", "The control did not confirm the" + " action.");
                    return;
                }
                inputConfirmed = true;
                if (!interactive && ordinary())
                    general.did(now.screen, nodeForCommit, action, typed);
                settle();
            } catch (RuntimeException denied) {
                invalid();
            }
        }

        private void verifyHome() {
            if (!live()) return;
            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
            android.content.ComponentName launcher = home.resolveActivity(getPackageManager());
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (launcher != null
                    && root != null
                    && launcher.getPackageName().equals(root.getPackageName()))
                end("home", "Returned Home. Task ended.");
            else end("unverified", "Could not verify Home.");
        }

        private void settle() {
            // Let the scroll animation and its fading thumb finish before binding pixels.
            main.postDelayed(
                    this::next,
                    theme || last.startsWith("scroll") || last.equals("swipe") ? 1750 : 950);
        }

        private void invalid() {
            end("invalid", "Action unavailable. Stopped.");
        }

        private boolean isGesture(String action) {
            return action.equals("tapAt") || action.equals("longPressAt") || action.equals("swipe");
        }

        private void gesture(Observation now, JSONObject d) throws JSONException {
            boolean swipe = "swipe".equals(last);
            if ((!interactive && !Access.PRACTICE.equals(target))
                    || d.length() != (swipe ? 5 : 3)) {
                invalid();
                return;
            }
            Rect b = now.bounds;
            int x = point(d, "x", b.left, b.width()), y = point(d, "y", b.top, b.height());
            int x2 = swipe ? point(d, "x2", b.left, b.width()) : x;
            int y2 = swipe ? point(d, "y2", b.top, b.height()) : y;
            if (interactive && now.covered(x, y, x2, y2)) {
                last = "covered";
                next();
                return;
            }
            if (!now.focused() || now.covered(x, y, x2, y2)) {
                end("covered", "Move the obstruction and retry.");
                return;
            }
            Path path = new Path();
            path.moveTo(x, y);
            if (swipe) path.lineTo(x2, y2);
            GestureDescription stroke =
                    new GestureDescription.Builder()
                            .addStroke(
                                    new GestureDescription.StrokeDescription(
                                            path,
                                            0,
                                            swipe ? 450 : last.equals("longPressAt") ? 750 : 80))
                            .build();
            // Like a semantic click, a gesture can open a different activity before
            // Android acknowledges completion. A chat handoff is checked on the next read.
            bound = null;
            gesture = true;
            if (!dispatchGesture(
                    stroke,
                    new GestureResultCallback() {
                        @Override
                        public void onCompleted(GestureDescription g) {
                            gesture = false;
                            if (live()) settle();
                        }

                        @Override
                        public void onCancelled(GestureDescription g) {
                            end("stopped", "Gesture interrupted.");
                        }
                    },
                    main)) invalid();
        }

        private int point(JSONObject d, String key, int start, int size) throws JSONException {
            int value = d.getInt(key);
            if (!(d.get(key) instanceof Integer)
                    || value < (interactive ? 0 : 50)
                    || value > (interactive ? 1000 : 950)) throw new IllegalArgumentException();
            return start + Math.min(size - 1, value * size / 1000);
        }

        private String describe(String action) {
            switch (action) {
                case "launch":
                    return apps.get(target);
                case "tap":
                case "tapAt":
                    return "Tap";
                case "type":
                    return "Enter text";
                case "longPress":
                    return "Long press";
                case "scrollDown":
                    return "Scroll down";
                case "scrollUp":
                    return "Scroll up";
                case "swipe":
                    return "Swipe";
                case "back":
                    return "Go back";
                default:
                    return "Checking";
            }
        }
    }
}
