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
    private static final Pattern CALL = Pattern.compile("[0-9a-f]{64}");
    private static final int TASK_LIMIT = 2000;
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
                                int window = chatWindow(AgentService.instance());
                                if (window < 0) return "stale";
                                JSONObject apps = new JSONObject(AppCatalog.chat(context));
                                refusal = unavailable(context);
                                if (refusal != null) return refusal;
                                if (chatWindow(AgentService.instance()) != window) return "stale";
                                return new JSONObject().put("apps", apps).toString();
                            });
            return result != null && result.startsWith("{")
                    ? result.getBytes(StandardCharsets.UTF_8)
                    : Decisions.state(result == null ? "unavailable" : result);
        }
        if (!start && !"cancel".equals(op)) return null;
        Object id = request.opt("taskId");
        // Names the tool call, if Codex did. Only the chat that made it is stopped or asked.
        boolean named = start && request.has("call");
        if (request.length() != (named ? 4 : start ? 3 : 2)
                || !(id instanceof String)
                || !ID.matcher((String) id).matches()) return Decisions.state("invalid");
        String taskId = (String) id;
        String state;
        if (start) {
            Object task = request.opt("task");
            if (!(task instanceof String) || !readable((String) task))
                return Decisions.state("invalid");
            Object call = named ? request.get("call") : "";
            if (!(call instanceof String) || named && !CALL.matcher((String) call).matches())
                return Decisions.state("invalid");
            // Do not let a timed-out caller start a task from the main queue later.
            AtomicBoolean settled = new AtomicBoolean();
            state = onMain(() -> start(context, taskId, (String) task, (String) call, settled));
            if (state == null) settled.compareAndSet(false, true);
        } else {
            // A late cancellation stays queued and still takes effect.
            state = onMain(() -> cancel(taskId));
        }
        return Decisions.state(state == null ? "unavailable" : state);
    }

    static boolean readable(String task) {
        return task.length() <= TASK_LIMIT
                && !task.replace("\u200c", "").replace("\u200d", "").isBlank()
                && Fields.input(task);
    }

    private static String unavailable(Context context) {
        if (!Access.builtIn(context) || !Access.enabled(context)) return "disabled";
        if (AgentService.running()) return "busy";
        return AgentService.instance() == null ? "unavailable" : null;
    }

    private static String start(
            Context context, String id, String task, String call, AtomicBoolean settled) {
        String refusal = unavailable(context);
        if (refusal != null) return refusal;
        int window = chatWindow(AgentService.instance());
        if (window < 0) return "stale";
        SharedPreferences claimed = context.getSharedPreferences("tasks", Context.MODE_PRIVATE);
        if (claimed.contains(id)) return "duplicate";
        if (!claimed.edit().putBoolean(id, true).commit() || !settled.compareAndSet(false, true))
            return "unavailable";
        lastId = id;
        return AgentService.startInteractive(id, task, call, window) ? "queued" : "unavailable";
    }

    private static String cancel(String id) throws JSONException, InterruptedException {
        if (!id.equals(lastId)) return "stale";
        AgentService.cancelTheme(id);
        JSONObject status = new JSONObject().put("taskId", id).put("op", "status");
        return new JSONObject(new String(Decisions.exchange(status), StandardCharsets.UTF_8))
                .getString("state");
    }

    /** Only a focused, visible chat in T3 Code or a visible Quick Chat card with a run counts. */
    static int chatWindow(AgentService service) {
        try {
            List<AccessibilityWindowInfo> windows = service.getWindows();
            int chat = appChat(service, windows);
            return chat >= 0 ? chat : QuickChatCard.window(windows);
        } catch (RuntimeException unavailable) {
            // A window or its client can go away during inspection.
            return -1;
        }
    }

    private static int appChat(AgentService service, List<AccessibilityWindowInfo> windows) {
        for (AccessibilityWindowInfo window : windows) {
            if (!window.isFocused()) continue;
            if (!window.isActive()
                    || window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) return -1;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) return -1;
            if (MobileChat.PACKAGE.contentEquals(name(root.getPackageName())))
                return Access.mobile(service) && MobileChat.visible(root, window.getId())
                        ? window.getId()
                        : -1;
            return webChat(root) ? window.getId() : -1;
        }
        return -1;
    }

    private static boolean webChat(AccessibilityNodeInfo root) {
        if (!Access.ASSISTANT.contentEquals(name(root.getPackageName()))) return false;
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
