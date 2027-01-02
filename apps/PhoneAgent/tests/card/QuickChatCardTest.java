package org.jesusos.phoneagent;

import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;

final class QuickChatCardTest {
    private static final String RUN = "org.jesusos.assistant:id/live_local_run";
    private static final int CARD = 38, APP = 7, BAR = 5;

    private static void check(boolean passed) {
        if (!passed) throw new AssertionError();
    }

    private static AccessibilityWindowInfo window(int id, int type, String view) {
        return new AccessibilityWindowInfo(id, type, new AccessibilityNodeInfo(id, view));
    }

    private static AccessibilityWindowInfo card(int id) {
        return window(id, AccessibilityWindowInfo.TYPE_SYSTEM, RUN);
    }

    private static AccessibilityWindowInfo app() {
        AccessibilityWindowInfo app = window(APP, AccessibilityWindowInfo.TYPE_APPLICATION, null);
        app.root.owner = "com.android.launcher3";
        return app;
    }

    private static AccessibilityWindowInfo bar() {
        AccessibilityWindowInfo bar = window(BAR, AccessibilityWindowInfo.TYPE_SYSTEM, null);
        bar.root.owner = "com.android.systemui";
        return bar;
    }

    private static void finds() {
        // The whole log has the focus and hides the app.
        AccessibilityWindowInfo card = card(CARD);
        card.focused = true;
        check(QuickChatCard.window(List.of(bar(), card)) == CARD);
        check(QuickChatCard.app(List.of(bar(), card)) == -1);
        // The small card leaves the focus to the app.
        card.focused = false;
        AccessibilityWindowInfo app = app();
        app.focused = true;
        check(QuickChatCard.window(List.of(bar(), card, app)) == CARD);
        check(QuickChatCard.window(List.of(app, card)) == CARD);
        check(QuickChatCard.app(List.of(bar(), card, app)) == APP);
    }

    private static void refuses() {
        AccessibilityWindowInfo app = app();
        app.focused = true;
        check(QuickChatCard.window(List.of()) == -1);
        check(QuickChatCard.window(List.of(bar(), app)) == -1);
        // The prompt, a finished chat, a linked machine, the line and the list don't have the view.
        for (String id : new String[] {null, "org.jesusos.assistant:id/live_panel", RUN + "_x"})
            check(
                    QuickChatCard.window(
                                    List.of(
                                            window(CARD, AccessibilityWindowInfo.TYPE_SYSTEM, id),
                                            app))
                            == -1);
        // Another app's overlay can use the same name for a view, but not this package.
        AccessibilityWindowInfo card = card(CARD);
        for (CharSequence owner : new CharSequence[] {"com.example.overlay", "", null}) {
            card.root.owner = owner;
            check(QuickChatCard.window(List.of(card, app)) == -1);
        }
        card = card(CARD);
        card.root = new AccessibilityNodeInfo(CARD, null, new AccessibilityNodeInfo(CARD, RUN));
        check(QuickChatCard.window(List.of(card, app)) == CARD);
        card.root.children[0].owner = "com.example.overlay";
        check(QuickChatCard.window(List.of(card, app)) == -1);
        card = card(CARD);
        card.root.visible = false;
        check(QuickChatCard.window(List.of(card, app)) == -1);
        card = card(CARD);
        card.root.window++;
        check(QuickChatCard.window(List.of(card, app)) == -1);
        card = card(CARD);
        card.root = null;
        check(QuickChatCard.window(List.of(card, app)) == -1);
        card = card(CARD);
        card.display = 1;
        check(QuickChatCard.window(List.of(card, app)) == -1);
        for (int type :
                new int[] {
                    AccessibilityWindowInfo.TYPE_APPLICATION,
                    AccessibilityWindowInfo.TYPE_INPUT_METHOD,
                    AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                }) check(QuickChatCard.window(List.of(window(CARD, type, RUN), app)) == -1);
        check(QuickChatCard.window(List.of(card(CARD), card(CARD + 1), app)) == -1);
    }

    /** With the notification shade or a foreign overlay in front, the user may not see the card. */
    private static void covered() {
        AccessibilityWindowInfo shade = bar(), app = app();
        check(QuickChatCard.window(List.of(card(CARD), app)) == -1);
        shade.focused = true;
        check(QuickChatCard.window(List.of(shade, card(CARD), app)) == -1);
        check(QuickChatCard.app(List.of(shade, card(CARD), app)) == -1);
        check(QuickChatCard.window(List.of(card(CARD), shade, app)) == -1);
    }

    private static void under() {
        AccessibilityWindowInfo card = card(CARD), app = app(), other = app(), pip = app();
        check(QuickChatCard.floats(List.of(app, card), CARD));
        check(!QuickChatCard.floats(List.of(app, card), APP));
        check(!QuickChatCard.floats(List.of(app), CARD));
        // A small card can have the focus too. The app still shows around it.
        card.focused = true;
        pip.pip = true;
        check(QuickChatCard.under(List.of(bar(), card, pip, app)) == APP);
        check(QuickChatCard.under(List.of(bar(), card, pip)) == -1);
        // On a split screen, either app may get the focus.
        check(QuickChatCard.under(List.of(card, app, other)) == -1);
        card.focused = false;
        app.focused = true;
        check(QuickChatCard.under(List.of(card, other, app)) == APP);
    }

    private static void holds() {
        // T3 Code itself has to stay in front.
        ChatHold chat = new ChatHold(APP, false, APP);
        check(chat.holds(APP, APP));
        check(!chat.holds(-1, APP) && !chat.holds(-1, -1) && !chat.holds(CARD, APP));
        // The card goes away when the task begins. The app under it stays.
        chat = new ChatHold(CARD, true, APP);
        check(chat.holds(CARD, APP) && chat.holds(-1, APP));
        check(!chat.holds(-1, APP + 1) && !chat.holds(-1, -1));
        check(chat.holds(-1, APP));
        // The whole log hid the app. The first one to show is the one it was over.
        chat = new ChatHold(CARD, true, -1);
        check(chat.holds(CARD, -1) && !chat.holds(-1, -1));
        check(chat.holds(-1, APP) && !chat.holds(-1, APP + 1) && chat.holds(-1, APP));
        check(!new ChatHold(-1, false, -1).holds(-1, -1));
    }

    public static void main(String[] args) {
        finds();
        refuses();
        covered();
        under();
        holds();
        System.out.println("Quick Chat card checks passed");
    }
}
