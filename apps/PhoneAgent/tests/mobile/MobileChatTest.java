package org.jesusos.phoneagent;

import android.view.accessibility.AccessibilityNodeInfo;

final class MobileChatTest {
    private static final String MARK = "jesus_local_chat";

    private static void check(boolean expected, AccessibilityNodeInfo root) {
        if (expected != MobileChat.visible(root, 42)) throw new AssertionError();
    }

    public static void main(String[] args) {
        AccessibilityNodeInfo marker = new AccessibilityNodeInfo(MARK);
        AccessibilityNodeInfo root =
                new AccessibilityNodeInfo(null, new AccessibilityNodeInfo(null, marker));
        check(true, root);
        check(false, null);
        check(false, new AccessibilityNodeInfo(null));
        check(false, new AccessibilityNodeInfo("jesus_local_chat_extra"));
        check(false, new AccessibilityNodeInfo("org.jesusos.mobile:id/" + MARK));
        check(false, new AccessibilityNodeInfo(null, marker, new AccessibilityNodeInfo(MARK)));
        check(false, new AccessibilityNodeInfo(null, marker, null));
        marker.window++;
        check(false, root);
        marker.window--;
        marker.visible = false;
        check(false, root);
        marker.visible = true;
        marker.owner = "foreign";
        check(false, root);
        marker.owner = MobileChat.PACKAGE;
        root.owner = "foreign";
        check(false, root);
        root.owner = MobileChat.PACKAGE;
        root.visible = false;
        check(false, root);
        root.visible = true;
        check(true, root);
        // Include unimportant views, as the service does. A long thread has many wrappers.
        AccessibilityNodeInfo[] rows = new AccessibilityNodeInfo[400];
        for (int i = 0; i < rows.length; i++) {
            rows[i] = new AccessibilityNodeInfo(null, new AccessibilityNodeInfo(null));
            rows[i].visible = i >= 350;
        }
        AccessibilityNodeInfo thread = new AccessibilityNodeInfo(null, rows);
        AccessibilityNodeInfo populated = new AccessibilityNodeInfo(null, marker, thread);
        check(true, populated);
        marker.owner = new StringBuilder(MobileChat.PACKAGE);
        check(true, populated);
        marker.owner = null;
        check(false, populated);
        marker.owner = MobileChat.PACKAGE;
        // Even after finding a match, inspect the tail for ambiguity and mixed ownership.
        AccessibilityNodeInfo tail = new AccessibilityNodeInfo(MARK);
        rows[399].children[0] = tail;
        check(false, populated);
        tail.visible = false;
        tail.owner = "foreign";
        check(false, populated);
        tail.owner = MobileChat.PACKAGE;
        tail.window++;
        check(false, populated);
        rows[399].children[0] = null;
        check(false, populated);
        // A malformed or oversized tree must not stall the service or grant access.
        root.children = new AccessibilityNodeInfo[] {root};
        check(false, root);
        root.children = new AccessibilityNodeInfo[4096];
        java.util.Arrays.setAll(root.children, i -> new AccessibilityNodeInfo(null));
        root.children[0] = marker;
        check(false, root);
        System.out.println("Native chat visibility checks passed");
    }
}
