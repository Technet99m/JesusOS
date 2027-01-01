package org.jesusos.jellyselectiontests;

import android.accessibilityservice.AccessibilityService;
import android.app.UiAutomation;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import java.util.function.BooleanSupplier;

/** A fresh, text-only invocation. The overlay is a system window, the dialog an app window. */
final class ReplyPrompt {
    private static final String APP = "org.jesusos.assistant";
    private static final String HINT = "Ask your agent";
    private final UiAutomation ui;
    private final Runnable guard;

    ReplyPrompt(UiAutomation ui, Runnable guard) {
        this.ui = ui;
        this.guard = guard;
    }

    void check(String origin) {
        await(15_000, () -> prompt() != null);
        // An unfocused overlay can be replaced by a dialog. Require a stable, usable prompt.
        AccessibilityNodeInfo first = prompt();
        require(first != null);
        int windowId = first.getWindowId();
        for (int i = 0; i < 4; i++) {
            SystemClock.sleep(800);
            guard.run();
            AccessibilityNodeInfo current = prompt();
            require(current != null && current.getWindowId() == windowId);
        }
        back(windowId);
        // The IME can consume the first Back. Never send another to the underlying app.
        await(5_000, () -> returned(origin) || !keyboard());
        if (!returned(origin)) {
            SystemClock.sleep(500);
            if (!returned(origin)) back(windowId);
        }
        await(5_000, () -> returned(origin) && !keyboard());
    }

    private void back(int windowId) {
        AccessibilityNodeInfo root = prompt();
        guard.run();
        require(
                root != null
                        && root.getWindowId() == windowId
                        && root.refresh()
                        && root.getWindow() != null
                        && root.getWindow().isFocused());
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
    }

    private boolean keyboard() {
        for (AccessibilityWindowInfo window : ui.getWindows())
            if (window.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) return true;
        return false;
    }

    private boolean returned(String origin) {
        ui.clearCache();
        boolean restored = false;
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null) continue;
            if (APP.contentEquals(owner(root)) && find(root, "live_panel") != null) return false;
            if (window.isFocused()
                    && window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                    && origin.contentEquals(owner(root))) restored = true;
        }
        return restored;
    }

    private AccessibilityNodeInfo prompt() {
        ui.clearCache();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            boolean dialog = window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION;
            if (!window.isFocused()
                    || (!dialog && window.getType() != AccessibilityWindowInfo.TYPE_SYSTEM))
                continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !APP.contentEquals(owner(root))) continue;
            AccessibilityNodeInfo panel = find(root, "live_panel");
            if (panel == null || !panel.isVisibleToUser()) continue;
            AccessibilityNodeInfo editor = find(panel, "live_text");
            AccessibilityNodeInfo send = find(panel, "live_send");
            if (editor == null
                    || !editor.isEnabled()
                    || !editor.isVisibleToUser()
                    || !editor.isEditable()
                    || !editor.isFocused()
                    || !editor.isShowingHintText()
                    || !HINT.equals(String.valueOf(editor.getHintText()))
                    || send == null
                    || !send.isVisibleToUser()
                    || !send.isClickable()
                    || send.isEnabled()
                    || !"Send".equals(String.valueOf(send.getContentDescription()))) return null;
            for (String id :
                    new String[] {
                        "live_picture_row",
                        "live_picture",
                        "live_picture_remove",
                        "live_rewrite",
                        "live_excerpt",
                        "live_header",
                        "live_actions"
                    }) require(find(panel, id) == null);
            AccessibilityNodeInfo status = find(panel, "live_status");
            if (dialog) {
                require(
                        status != null
                                && status.isVisibleToUser()
                                && "Text only · Screen not shared"
                                        .equals(String.valueOf(status.getText())));
            } else require(status == null);
            return root;
        }
        return null;
    }

    private static CharSequence owner(AccessibilityNodeInfo node) {
        return node.getPackageName() == null ? "" : node.getPackageName();
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo root, String id) {
        List<AccessibilityNodeInfo> matches =
                root.findAccessibilityNodeInfosByViewId(APP + ":id/" + id);
        if (matches.isEmpty()) return null;
        require(matches.size() == 1 && APP.contentEquals(owner(matches.get(0))));
        return matches.get(0);
    }

    private void await(long ms, BooleanSupplier check) {
        long until = SystemClock.elapsedRealtime() + ms;
        while (true) {
            guard.run();
            if (check.getAsBoolean()) return;
            require(SystemClock.elapsedRealtime() < until);
            SystemClock.sleep(150);
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
