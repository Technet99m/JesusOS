package org.jesusos.phoneagent;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.WindowManager.LayoutParams;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Asks the person holding the phone before an agent's request becomes a task. A request carries no
 * authority of its own. All state is in memory and stays on the main thread, so a prompt or grant
 * never survives the process.
 */
final class InteractiveConsent {
    private static final Pattern ID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final int TASK_LIMIT = 500;
    private static final long PROMPT_MS = 30000;
    // The caller polls every 500 ms. Withdraw the prompt if nobody is waiting for the answer.
    private static final long CALLER_MS = 5000;
    private static final long CHECK_MS = 500;
    // A tap already on its way to the assistant must not approve a prompt that just appeared.
    private static final long GUARD_MS = 800;
    private static final long MAIN_MS = 2000;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Runnable check = InteractiveConsent::check;

    private static Prompt prompt;
    private static String lastId, lastState;

    private static final class Prompt {
        final String id, task;
        final AgentService service;
        final Configuration config;
        final long shown = SystemClock.elapsedRealtime();
        long polled = shown;
        View view;
        String app;

        Prompt(String id, String task, AgentService service) {
            this.id = id;
            this.task = task;
            this.service = service;
            config = new Configuration(service.getResources().getConfiguration());
        }
    }

    /** Returns null for an operation that belongs to the running task. Never waits for a person. */
    static byte[] handle(Context context, JSONObject request)
            throws JSONException, InterruptedException {
        String op = request.optString("op");
        boolean start = "start".equals(op);
        if (!start && !"approval".equals(op) && !"cancel".equals(op)) return null;
        Object id = request.opt("taskId");
        if (request.length() != (start ? 3 : 2)
                || !(id instanceof String)
                || !ID.matcher((String) id).matches()) return Decisions.state("invalid");
        String taskId = (String) id;
        String state;
        if (start) {
            Object task = request.opt("task");
            if (!(task instanceof String) || !readable((String) task))
                return Decisions.state("invalid");
            // Whoever settles first decides. A timed-out start can never show a prompt later.
            AtomicBoolean settled = new AtomicBoolean();
            state = onMain(() -> start(context, taskId, (String) task, settled));
            if (state == null && !settled.compareAndSet(false, true)) state = "pending";
        } else if ("approval".equals(op)) {
            state = onMain(() -> approval(taskId));
        } else {
            // A late cancellation stays queued and still takes effect.
            state = onMain(() -> cancel(taskId));
        }
        return Decisions.state(state == null ? "unavailable" : state);
    }

    /** What the person reads must be all that the model receives, on one plain line of text. */
    static boolean readable(String task) {
        if (task.isEmpty()
                || task.length() > TASK_LIMIT
                || task.startsWith(" ")
                || task.endsWith(" ")
                || task.contains("  ")) return false;
        int marks = 0;
        boolean visible = false;
        for (int i = 0; i < task.length(); ) {
            int c = task.codePointAt(i);
            i += Character.charCount(c);
            switch (Character.getType(c)) {
                case Character.CONTROL:
                case Character.FORMAT:
                case Character.SURROGATE:
                case Character.PRIVATE_USE:
                case Character.UNASSIGNED:
                case Character.LINE_SEPARATOR:
                case Character.PARAGRAPH_SEPARATOR:
                    return false;
                case Character.SPACE_SEPARATOR:
                    if (c != ' ') return false;
                    marks = 0;
                    break;
                case Character.NON_SPACING_MARK:
                case Character.ENCLOSING_MARK:
                    // Stacked marks can be drawn over the neighbouring text.
                    if (!visible || ++marks > 3 || blank(c)) return false;
                    break;
                default:
                    if (blank(c)) return false;
                    marks = 0;
                    visible = true;
            }
        }
        return visible;
    }

    // Drawn as nothing, although Unicode classes them as letters, marks or symbols.
    private static boolean blank(int c) {
        return c == 0x034F
                || c == 0x115F
                || c == 0x1160
                || c == 0x17B4
                || c == 0x17B5
                || (c >= 0x180B && c <= 0x180F)
                || c == 0x2800
                || c == 0x3164
                || (c >= 0xFE00 && c <= 0xFE0F)
                || c == 0xFFA0
                || (c >= 0xE0100 && c <= 0xE01EF);
    }

    private static String start(Context context, String id, String task, AtomicBoolean settled) {
        check();
        if (!Access.enabled(context)) return "disabled";
        if (prompt != null || AgentService.running()) return "busy";
        AgentService service = AgentService.instance();
        if (service == null) return "unavailable";
        if (!assistantInFront(service)) return "stale";
        Map<String, String> apps = Access.apps(context);
        if (apps.isEmpty() && !ThemeScope.ENABLE.equals(task)) return "unavailable";
        // Shares TaskProvider's record of claimed IDs. One ID can ask once, even after a restart.
        SharedPreferences claimed = context.getSharedPreferences("tasks", Context.MODE_PRIVATE);
        if (claimed.contains(id)) return "duplicate";
        if (!claimed.edit().putBoolean(id, true).commit() || !settled.compareAndSet(false, true))
            return "unavailable";
        Prompt next = new Prompt(id, task, service);
        prompt = next;
        try {
            show(next, apps);
        } catch (RuntimeException failed) {
            finish(next, "unavailable");
            return "unavailable";
        }
        main.postDelayed(check, CHECK_MS);
        return "pending";
    }

    private static String approval(String id) {
        check();
        if (prompt != null && id.equals(prompt.id)) {
            prompt.polled = SystemClock.elapsedRealtime();
            return "pending";
        }
        return id.equals(lastId) ? lastState : "stale";
    }

    private static String cancel(String id) throws JSONException, InterruptedException {
        if (prompt != null && id.equals(prompt.id)) {
            finish(prompt, "cancelled");
            return "cancelled";
        }
        if (!id.equals(lastId)) return "stale";
        if (!"queued".equals(lastState)) return lastState;
        AgentService.cancelTheme(id);
        // The task may have ended by itself, or been replaced by one started on the phone.
        JSONObject status = new JSONObject().put("taskId", id).put("op", "status");
        return new JSONObject(new String(Decisions.exchange(status), StandardCharsets.UTF_8))
                .getString("state");
    }

    /** Called on the main thread when the accessibility service goes away. */
    static void close() {
        if (prompt != null) finish(prompt, "stale");
    }

    private static void show(Prompt p, Map<String, String> apps) {
        View view = LayoutInflater.from(p.service).inflate(R.layout.interactive_consent, null);
        p.view = view;
        // The window covers the assistant, so a missed tap cannot reach the page behind it.
        view.setOnTouchListener((v, event) -> true);
        ((TextView) view.findViewById(R.id.consent_request)).setText(p.task);
        TextView scope = view.findViewById(R.id.consent_scope);
        RadioGroup choices = view.findViewById(R.id.consent_apps);
        if (ThemeScope.ENABLE.equals(p.task)) {
            p.app = ThemeScope.PACKAGE;
            scope.setText(R.string.consent_scope_theme);
        } else {
            p.app = TaskText.namedApp(p.task, apps);
            if (p.app != null) {
                scope.setText(
                        p.service.getString(
                                R.string.consent_scope, apps.get(p.app) + " (" + p.app + ")"));
            } else {
                scope.setText(
                        p.service.getString(
                                R.string.consent_scope,
                                p.service.getString(R.string.consent_choose)));
                choices.setVisibility(View.VISIBLE);
                for (Map.Entry<String, String> app : apps.entrySet()) {
                    RadioButton option = new RadioButton(p.service);
                    option.setId(View.generateViewId());
                    option.setText(app.getValue() + " (" + app.getKey() + ")");
                    option.setTag(app.getKey());
                    option.setFilterTouchesWhenObscured(true);
                    choices.addView(option);
                }
            }
        }
        View start = view.findViewById(R.id.consent_start);
        View scroll = view.findViewById(R.id.consent_scroll);
        View more = view.findViewById(R.id.consent_more);
        // Start stays off until the end of the request and its scope has been on screen.
        Runnable enable =
                () -> {
                    if (prompt != p || start.isEnabled()) return;
                    boolean unread = !scroll.isLaidOut() || scroll.canScrollVertically(1);
                    more.setVisibility(unread ? View.VISIBLE : View.GONE);
                    if (p.app != null
                            && !unread
                            && SystemClock.elapsedRealtime() - p.shown >= GUARD_MS)
                        start.setEnabled(true);
                };
        choices.setOnCheckedChangeListener(
                (group, selected) -> {
                    View option = group.findViewById(selected);
                    p.app = option == null ? null : (String) option.getTag();
                    start.setEnabled(false);
                    enable.run();
                });
        start.setEnabled(false);
        start.setOnClickListener(v -> accept(p));
        view.findViewById(R.id.consent_decline).setOnClickListener(v -> finish(p, "declined"));
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> enable.run());
        view.addOnAttachStateChangeListener(
                new View.OnAttachStateChangeListener() {
                    @Override
                    public void onViewAttachedToWindow(View v) {
                        v.postDelayed(enable, GUARD_MS);
                    }

                    @Override
                    public void onViewDetachedFromWindow(View v) {
                        // Android removed the window, for example with the service.
                        finish(p, "stale");
                    }
                });
        // Not focusable: the assistant keeps focus, which proves that it is still in front.
        LayoutParams params =
                new LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                        LayoutParams.FLAG_NOT_FOCUSABLE | LayoutParams.FLAG_SECURE,
                        PixelFormat.TRANSLUCENT);
        params.setTitle("Phone Use request");
        p.service.getSystemService(WindowManager.class).addView(view, params);
    }

    private static void accept(Prompt p) {
        if (prompt != p) return;
        String reason = ended(p);
        if (reason != null) {
            finish(p, reason);
            return;
        }
        finish(p, "unavailable");
        try {
            if (AgentService.startInteractive(p.id, p.task, p.app)) lastState = "queued";
            else if (AgentService.running()) lastState = "busy";
        } catch (RuntimeException failed) {
            Log.e("PhoneUse", "Could not start the approved task");
        }
    }

    private static void check() {
        main.removeCallbacks(check);
        Prompt p = prompt;
        if (p == null) return;
        String reason = ended(p);
        if (reason != null) {
            finish(p, reason);
            return;
        }
        long left = p.shown + PROMPT_MS - SystemClock.elapsedRealtime();
        main.postDelayed(check, Math.max(0, Math.min(CHECK_MS, left)));
    }

    /** The reason a prompt can no longer be approved, or null. */
    private static String ended(Prompt p) {
        long now = SystemClock.elapsedRealtime();
        if (now - p.shown >= PROMPT_MS) return "timeout";
        if (AgentService.running()) return "busy";
        if (now - p.polled >= CALLER_MS
                || AgentService.instance() != p.service
                || !Access.enabled(p.service)
                || p.config.diff(p.service.getResources().getConfiguration()) != 0
                || !assistantInFront(p.service)) return "stale";
        return null;
    }

    /** Only the first outcome counts. */
    private static void finish(Prompt p, String state) {
        if (prompt != p) return;
        prompt = null;
        lastId = p.id;
        lastState = state;
        main.removeCallbacks(check);
        if (p.view == null) return;
        try {
            p.service.getSystemService(WindowManager.class).removeViewImmediate(p.view);
        } catch (IllegalArgumentException absent) {
            // Android never added the window or has already removed it.
        }
    }

    /** The focused window must be the assistant's T3 screen with its web page showing. */
    private static boolean assistantInFront(AgentService service) {
        for (AccessibilityWindowInfo window : service.getWindows()) {
            if (!window.isFocused()) continue;
            if (!window.isActive() || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION)
                return false;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !Access.ASSISTANT.contentEquals(name(root.getPackageName())))
                return false;
            List<AccessibilityNodeInfo> pages =
                    root.findAccessibilityNodeInfosByViewId(Access.ASSISTANT + ":id/t3_content");
            if (pages.size() != 1) return false;
            AccessibilityNodeInfo content = pages.get(0);
            for (int i = 0; i < content.getChildCount(); i++) {
                AccessibilityNodeInfo child = content.getChild(i);
                if (child != null
                        && child.isVisibleToUser()
                        && "android.webkit.WebView".contentEquals(name(child.getClassName())))
                    return true;
            }
            return false;
        }
        return false;
    }

    private static CharSequence name(CharSequence value) {
        return value == null ? "" : value;
    }

    private static String onMain(Callable<String> work) throws InterruptedException {
        FutureTask<String> task = new FutureTask<>(work);
        if (!main.post(task)) return null;
        try {
            return task.get(MAIN_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException late) {
            return null;
        } catch (ExecutionException failed) {
            // Never print any part of a request.
            Log.e("PhoneUse", "Could not handle the request");
            return null;
        }
    }
}
