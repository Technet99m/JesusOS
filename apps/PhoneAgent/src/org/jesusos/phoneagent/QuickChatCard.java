package org.jesusos.phoneagent;

import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;

/**
 * The assistant's Quick Chat card. It floats over the app in front, so Android reports a system
 * window and often leaves the focus with that app. Never inspect or match the text of a
 * conversation.
 */
final class QuickChatCard {
    private static final String OWNER = "org.jesusos.assistant";

    /** The card has this view only while it shows a run on this phone that hasn't been stopped. */
    private static final String RUN = OWNER + ":id/live_local_run";

    private QuickChatCard() {}

    /** The window of the one visible card with a run, or -1. Nothing else may have the focus. */
    static int window(List<AccessibilityWindowInfo> windows) {
        int found = -1;
        boolean free = false;
        for (AccessibilityWindowInfo window : windows) {
            boolean card = card(window);
            if (card && found >= 0) return -1;
            if (card) found = window.getId();
            // The notification shade or another overlay that has the focus may hide the card.
            if (window.isFocused())
                free = card || window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION;
        }
        return free ? found : -1;
    }

    /** The app window with the focus, or -1. */
    static int app(List<AccessibilityWindowInfo> windows) {
        for (AccessibilityWindowInfo window : windows)
            if (window.isFocused())
                return window.getType() == AccessibilityWindowInfo.TYPE_APPLICATION
                        ? window.getId()
                        : -1;
        return -1;
    }

    /** Whether the chat in this window is the card. {@link #window} has already checked it. */
    static boolean floats(List<AccessibilityWindowInfo> windows, int chat) {
        for (AccessibilityWindowInfo window : windows)
            if (window.getId() == chat)
                return window.getType() == AccessibilityWindowInfo.TYPE_SYSTEM;
        return false;
    }

    /** The app under the card, or -1 if the card has the focus and it isn't clear which it is. */
    static int under(List<AccessibilityWindowInfo> windows) {
        int app = app(windows);
        if (app >= 0) return app;
        for (AccessibilityWindowInfo window : windows) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                    || window.isInPictureInPictureMode()) continue;
            if (app >= 0) return -1;
            app = window.getId();
        }
        return app;
    }

    private static boolean card(AccessibilityWindowInfo window) {
        if (window.getType() != AccessibilityWindowInfo.TYPE_SYSTEM
                || window.getDisplayId() != Display.DEFAULT_DISPLAY) return false;
        // Android replaces a package name that doesn't belong to the window's own process.
        AccessibilityNodeInfo root = window.getRoot();
        if (root == null || !owned(root, window)) return false;
        List<AccessibilityNodeInfo> runs = root.findAccessibilityNodeInfosByViewId(RUN);
        return runs.size() == 1 && owned(runs.get(0), window);
    }

    private static boolean owned(AccessibilityNodeInfo node, AccessibilityWindowInfo window) {
        CharSequence owner = node.getPackageName();
        return owner != null
                && OWNER.contentEquals(owner)
                && node.getWindowId() == window.getId()
                && node.isVisibleToUser();
    }
}
