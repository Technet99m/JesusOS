package org.jesusos.phoneagent;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Local chat requests. Access is controlled by the two phone settings and app exclusions. */
final class InteractiveConsent {
    private static final Pattern ID =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}");
    private static final int TASK_LIMIT = 500;
    private static final long MAIN_MS = 3000;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static String lastId;

    /** Returns null for an operation that belongs to the running task. Never waits for a person. */
    static byte[] handle(Context context, JSONObject request)
            throws JSONException, InterruptedException {
        String op = request.optString("op");
        boolean start = "start".equals(op);
        if ("apps".equals(op)) {
            if (request.length() != 1) return Decisions.state("invalid");
            String result =
                    onMain(
                            () -> {
                                String refusal = unavailable(context);
                                if (refusal != null) return refusal;
                                JSONObject apps = new JSONObject(Access.apps(context));
                                refusal = unavailable(context);
                                return refusal != null
                                        ? refusal
                                        : new JSONObject().put("apps", apps).toString();
                            });
            return result != null && result.startsWith("{")
                    ? result.getBytes(StandardCharsets.UTF_8)
                    : Decisions.state(result == null ? "unavailable" : result);
        }
        if (!start && !"cancel".equals(op)) return null;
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
            // Do not let a timed-out caller start a task from the main queue later.
            AtomicBoolean settled = new AtomicBoolean();
            state = onMain(() -> start(context, taskId, (String) task, settled));
            if (state == null) settled.compareAndSet(false, true);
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

    private static String unavailable(Context context) {
        if (!Access.builtIn(context) || !Access.enabled(context)) return "disabled";
        if (AgentService.running()) return "busy";
        AgentService service = AgentService.instance();
        if (service == null) return "unavailable";
        return assistantInFront(service) ? null : "stale";
    }

    private static String start(Context context, String id, String task, AtomicBoolean settled) {
        String refusal = unavailable(context);
        if (refusal != null) return refusal;
        SharedPreferences claimed = context.getSharedPreferences("tasks", Context.MODE_PRIVATE);
        if (claimed.contains(id)) return "duplicate";
        if (!claimed.edit().putBoolean(id, true).commit() || !settled.compareAndSet(false, true))
            return "unavailable";
        lastId = id;
        return AgentService.startInteractive(id, task) ? "queued" : "unavailable";
    }

    private static String cancel(String id) throws JSONException, InterruptedException {
        if (!id.equals(lastId)) return "stale";
        AgentService.cancelTheme(id);
        JSONObject status = new JSONObject().put("taskId", id).put("op", "status");
        return new JSONObject(new String(Decisions.exchange(status), StandardCharsets.UTF_8))
                .getString("state");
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
