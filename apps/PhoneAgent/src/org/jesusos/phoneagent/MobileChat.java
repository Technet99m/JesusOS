package org.jesusos.phoneagent;

import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayDeque;

/** The signed client's local chat marker. Never inspect or match the text of a conversation. */
final class MobileChat {
    static final String PACKAGE = "org.jesusos.mobile";
    private static final String VIEW = "jesus_local_chat";
    private static final int LIMIT = 512;

    private MobileChat() {}

    /** React Native exposes a testID directly, without an Android resource namespace. */
    static boolean visible(AccessibilityNodeInfo root, int window) {
        if (root == null || window < 0 || !root.isVisibleToUser()) return false;
        ArrayDeque<AccessibilityNodeInfo> pending = new ArrayDeque<>();
        pending.add(root);
        int remaining = LIMIT - 1;
        boolean found = false;
        while (!pending.isEmpty()) {
            AccessibilityNodeInfo node = pending.removeFirst();
            if (!PACKAGE.equals(node.getPackageName()) || node.getWindowId() != window)
                return false;
            if (VIEW.equals(node.getViewIdResourceName()) && node.isVisibleToUser()) {
                if (found) return false;
                found = true;
            }
            int count = node.getChildCount();
            if (count > remaining) return false;
            remaining -= count;
            for (int i = 0; i < count; i++) {
                AccessibilityNodeInfo child = node.getChild(i);
                if (child == null) return false;
                pending.add(child);
            }
        }
        return found;
    }
}
