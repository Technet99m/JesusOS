package org.jesusos.jellyselectiontests;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Selects two comments on a page the host opened in Jelly and offers each to the assistant from the
 * selection menu. It only ever discards the preview, so it never creates a draft.
 */
public final class JellySelectionTests extends Instrumentation {
    private static final String SELF = "org.jesusos.jellyselectiontests";
    private static final String JELLY = "org.lineageos.jelly";
    private static final String APP = "org.jesusos.assistant";
    private static final String LABEL = "New local draft";
    private static final String FIRST = "Riverstone";
    private static final String SECOND = "Amberleaf";
    private static final String WEB_VIEW = "android.webkit.WebView";
    // SystemUI renders the menu inside Jelly's popup window when the system toolbar is enabled.
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String OPEN_OVERFLOW = "More options";
    private static final String CLOSE_OVERFLOW = "Close overflow";
    private static final int TAP_MS = 50;
    private static final int LONG_PRESS_MS = 900;

    private final List<String> passed = new ArrayList<>();
    private String stage = "setup";
    private String marker;
    private UiAutomation ui;
    private UserManager users;
    private KeyguardManager lock;
    private long deadline;
    private int pageWindow;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        marker = arguments == null ? null : arguments.getString("marker");
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            deadline = SystemClock.elapsedRealtime() + 55_000;
            setUp();
            stage = "page";
            awaitPage();
            require(popups().isEmpty());
            passed.add(stage);
            offer("first", FIRST);
            offer("second", SECOND);
            stage = "returned";
            settle();
            awaitPage();
            require(windows(APP).isEmpty());
            passed.add(stage);
            result.putString("passed", String.join(",", passed));
            result.putString("result", "PASS");
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return the screen contents or exception messages.
            int line = 0;
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (getClass().getName().equals(frame.getClassName())
                        && !"require".equals(frame.getMethodName())
                        && !"await".equals(frame.getMethodName())) {
                    line = Math.max(0, frame.getLineNumber());
                    break;
                }
            }
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            result.putInt("line", line);
        }
        finish(code, result);
    }

    private void setUp() throws Exception {
        require(marker != null && marker.matches("ThreadCheck[0-9a-f]{12}"));
        Context self = getTargetContext();
        require(SELF.equals(self.getPackageName()));
        require((self.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        require(Build.VERSION.SDK_INT == 37 && "userdebug".equals(Build.TYPE));
        require("lineage_sdk_phone_x86_64".equals(Build.PRODUCT));
        require("LineageOS Android SDK built for x86_64".equals(Build.MODEL));
        require("emu64x".equals(Build.DEVICE) && "x86_64".equals(Build.SUPPORTED_ABIS[0]));
        PackageInfo info =
                self.getPackageManager().getPackageInfo(SELF, PackageManager.GET_PERMISSIONS);
        require(info.requestedPermissions == null || info.requestedPermissions.length == 0);
        users = self.getSystemService(UserManager.class);
        lock = self.getSystemService(KeyguardManager.class);
        guard();
        var locales = self.getResources().getConfiguration().getLocales();
        require("en".equals(locales.get(0).getLanguage()));
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo service = ui.getServiceInfo();
        service.flags |=
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ui.setServiceInfo(service);
    }

    private void guard() {
        require(SystemClock.elapsedRealtime() < deadline);
        require(users.isSystemUser() && users.isUserForeground() && users.isUserUnlocked());
        require(!lock.isKeyguardLocked() && !lock.isDeviceLocked());
        require(!lock.isKeyguardSecure() && !lock.isDeviceSecure());
    }

    /** Selects one comment, checks the assistant's preview of it and discards that preview. */
    private void offer(String step, String word) {
        stage = step + "_select";
        // WebView keeps the previous selection and its menu after the assistant closes.
        if (word.equals(SECOND)) clearSelection();
        AccessibilityNodeInfo comment = locate(word);
        Rect bounds = bounds(comment);
        // The center of a full-width block would miss a short word.
        require(bounds.width() <= 8 * bounds.height());
        touch(comment, LONG_PRESS_MS);
        await(6_000, () -> menuButton(LABEL) != null || menuButton(OPEN_OVERFLOW) != null);

        stage = step + "_menu";
        AccessibilityNodeInfo item = findMenuItem();
        passed.add(stage);

        stage = step + "_preview";
        click(item, JELLY, LABEL);
        awaitPreview("Shared text:\n> " + word);
        passed.add(stage);

        stage = step + "_discard";
        AccessibilityNodeInfo discard = shareNode("share_discard");
        require(discard != null && "Discard".contentEquals(text(discard)));
        click(discard, APP, "Discard");
        await(6_000, () -> JELLY.equals(activePackage()) && windows(APP).isEmpty());
        awaitPage();
        passed.add(stage);
    }

    /** Waits for the marker and both comments, each exactly once, in Jelly's WebView. */
    private void awaitPage() {
        await(
                15_000,
                () -> {
                    if (!JELLY.equals(activePackage())) return false;
                    AccessibilityNodeInfo web = webView();
                    if (web == null) return false;
                    pageWindow = web.getWindowId();
                    return word(marker) != null && word(FIRST) != null && word(SECOND) != null;
                });
    }

    /** Taps known page text that no menu or selection handle covers. */
    private void clearSelection() {
        settle();
        AccessibilityNodeInfo target = locate(marker);
        if (!uncovered(target)) target = locate(SECOND);
        touch(target, TAP_MS);
        settle();
        await(6_000, () -> popups().isEmpty());
    }

    private AccessibilityNodeInfo webView() {
        List<AccessibilityNodeInfo> all =
                find(windows(JELLY), node -> WEB_VIEW.contentEquals(string(node.getClassName())));
        // The view and the root of its page both report this class. Keep the view.
        List<AccessibilityNodeInfo> views = new ArrayList<>(all);
        views.removeIf(node -> inside(node, all));
        require(views.size() <= 1);
        return views.isEmpty() ? null : views.get(0);
    }

    /** Returns the one innermost page node with this exact text, or null. */
    private AccessibilityNodeInfo word(String word) {
        AccessibilityNodeInfo web = webView();
        if (web == null) return null;
        List<AccessibilityNodeInfo> all = find(List.of(web), n -> word.contentEquals(text(n)));
        List<AccessibilityNodeInfo> nodes = new ArrayList<>(all);
        nodes.removeIf(node -> all.stream().anyMatch(other -> inside(other, List.of(node))));
        require(nodes.size() <= 1);
        return nodes.isEmpty() ? null : nodes.get(0);
    }

    private static boolean inside(AccessibilityNodeInfo node, List<AccessibilityNodeInfo> outer) {
        int depth = 0;
        for (AccessibilityNodeInfo up = node.getParent(); up != null; up = up.getParent()) {
            require(++depth <= 64);
            if (outer.contains(up)) return true;
        }
        return false;
    }

    /** Returns the page text once its bounds stop moving. */
    private AccessibilityNodeInfo locate(String word) {
        AccessibilityNodeInfo[] found = new AccessibilityNodeInfo[1];
        await(
                6_000,
                () -> {
                    AccessibilityNodeInfo before = word(word);
                    settle();
                    found[0] = word(word);
                    return before != null
                            && found[0] != null
                            && bounds(before).equals(bounds(found[0]));
                });
        AccessibilityNodeInfo web = webView();
        require(web != null && web.getWindowId() == found[0].getWindowId());
        require(!bounds(found[0]).isEmpty() && bounds(web).contains(bounds(found[0])));
        return found[0];
    }

    /** Checks that the topmost window at the center of this node is the page's own window. */
    private boolean uncovered(AccessibilityNodeInfo node) {
        Rect bounds = bounds(node);
        ui.clearCache();
        // Android lists the windows from top to bottom.
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            Region region = new Region();
            window.getRegionInScreen(region);
            if (region.contains(bounds.centerX(), bounds.centerY()))
                return window.getId() == node.getWindowId();
        }
        return false;
    }

    /** Touches the center of a node that the caller has just located and found uncovered. */
    private void touch(AccessibilityNodeInfo node, int holdMs) {
        guard();
        require(JELLY.equals(activePackage()));
        Rect bounds = bounds(node);
        String expected = text(node).toString();
        require(node.getWindowId() == pageWindow && node.refresh() && node.isVisibleToUser());
        require(expected.contentEquals(text(node)) && bounds.equals(bounds(node)));
        require(uncovered(node));
        long down = SystemClock.uptimeMillis();
        inject(down, MotionEvent.ACTION_DOWN, bounds);
        boolean release = false;
        try {
            SystemClock.sleep(holdMs);
            guard();
            require(JELLY.equals(activePackage()));
            release = true;
        } finally {
            inject(down, release ? MotionEvent.ACTION_UP : MotionEvent.ACTION_CANCEL, bounds);
        }
    }

    private void inject(long down, int action, Rect bounds) {
        MotionEvent.PointerProperties finger = new MotionEvent.PointerProperties();
        finger.id = 0;
        finger.toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords point = new MotionEvent.PointerCoords();
        point.x = bounds.centerX();
        point.y = bounds.centerY();
        point.pressure = 1;
        point.size = 1;
        MotionEvent event =
                MotionEvent.obtain(
                        down,
                        SystemClock.uptimeMillis(),
                        action,
                        1,
                        new MotionEvent.PointerProperties[] {finger},
                        new MotionEvent.PointerCoords[] {point},
                        0,
                        0,
                        1,
                        1,
                        0,
                        0,
                        InputDevice.SOURCE_TOUCHSCREEN,
                        0);
        try {
            require(ui.injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    /** Finds the assistant's item, opening and scrolling the menu's overflow list if needed. */
    private AccessibilityNodeInfo findMenuItem() {
        long until = SystemClock.elapsedRealtime() + 12_000;
        int opened = 0;
        while (SystemClock.elapsedRealtime() < until) {
            settle();
            guard();
            AccessibilityNodeInfo item = menuButton(LABEL);
            if (item != null) return item;
            if (menuButton(CLOSE_OVERFLOW) != null) {
                List<AccessibilityNodeInfo> lists =
                        find(
                                popups(),
                                node ->
                                        node.getActionList()
                                                .contains(
                                                        AccessibilityNodeInfo.AccessibilityAction
                                                                .ACTION_SCROLL_FORWARD));
                require(lists.size() <= 1);
                if (!lists.isEmpty()) {
                    require(menuNode(lists.get(0)) && JELLY.equals(activePackage()));
                    lists.get(0).performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                }
            } else {
                // A late update can close the overflow list again.
                AccessibilityNodeInfo more = menuButton(OPEN_OVERFLOW);
                if (more != null) {
                    require(++opened <= 3);
                    click(more, JELLY, OPEN_OVERFLOW);
                }
            }
            SystemClock.sleep(300);
        }
        throw new AssertionError();
    }

    /** Returns the one clickable menu entry with this exact label, or null. */
    private AccessibilityNodeInfo menuButton(String label) {
        AccessibilityNodeInfo result = null;
        for (AccessibilityNodeInfo node :
                find(
                        popups(),
                        n ->
                                label.contentEquals(text(n))
                                        || label.contentEquals(
                                                string(n.getContentDescription())))) {
            int depth = 0;
            while (node != null && !node.isClickable()) {
                require(++depth <= 64);
                node = node.getParent();
            }
            // The tree can change while it is read. The caller looks again.
            if (node == null) return null;
            require(menuNode(node) && (result == null || result.equals(node)));
            result = node;
        }
        return result;
    }

    private static boolean menuNode(AccessibilityNodeInfo node) {
        CharSequence owner = string(node.getPackageName());
        return (JELLY.contentEquals(owner) || SYSTEM_UI.contentEquals(owner))
                && !node.isEditable()
                && !node.isPassword();
    }

    private void awaitPreview(String expected) {
        await(
                6_000,
                () -> {
                    if (!APP.equals(activePackage())) return false;
                    AccessibilityNodeInfo preview = shareNode("share_text");
                    return preview != null && expected.contentEquals(text(preview));
                });
        settle();
        require(expected.contentEquals(text(shareNode("share_text"))));
        require(shareNode("share_shortened") == null && shareNode("share_links") == null);
    }

    private AccessibilityNodeInfo shareNode(String id) {
        List<AccessibilityNodeInfo> nodes =
                find(
                        windows(APP),
                        node -> (APP + ":id/" + id).equals(node.getViewIdResourceName()));
        require(nodes.size() <= 1);
        return nodes.isEmpty() ? null : nodes.get(0);
    }

    /** Clicks only while the expected app is in front. */
    private void click(AccessibilityNodeInfo node, String front, String label) {
        guard();
        require(front.equals(activePackage()));
        require(node.refresh() && node.isVisibleToUser() && node.isEnabled() && node.isClickable());
        if (APP.equals(front)) {
            require(node.equals(shareNode("share_discard")) && label.contentEquals(text(node)));
        } else {
            // A delayed menu update can rebind a row to another action.
            require(node.equals(menuButton(label)));
        }
        require(node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private String activePackage() {
        ui.clearCache();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        return root == null ? null : string(root.getPackageName()).toString();
    }

    /** Returns the roots of the app's own windows. No other window's nodes are searched. */
    private List<AccessibilityNodeInfo> windows(String owner) {
        ui.clearCache();
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null && owner.contentEquals(string(root.getPackageName()))) roots.add(root);
        }
        return roots;
    }

    /** Returns Jelly's windows other than the page, so page text never counts as a menu. */
    private List<AccessibilityNodeInfo> popups() {
        List<AccessibilityNodeInfo> roots = windows(JELLY);
        roots.removeIf(root -> root.getWindowId() == pageWindow);
        return roots;
    }

    /** Walks the tree, because Android's own searches skip a menu embedded by SystemUI. */
    private static List<AccessibilityNodeInfo> find(
            List<AccessibilityNodeInfo> roots, Predicate<AccessibilityNodeInfo> matches) {
        List<AccessibilityNodeInfo> queue = new ArrayList<>(roots);
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        for (int i = 0; i < queue.size(); i++) {
            require(i < 500);
            AccessibilityNodeInfo node = queue.get(i);
            if (node.isVisibleToUser() && matches.test(node)) found.add(node);
            for (int child = 0; child < node.getChildCount(); child++) {
                AccessibilityNodeInfo next = node.getChild(child);
                if (next != null) queue.add(next);
            }
        }
        return found;
    }

    private static Rect bounds(AccessibilityNodeInfo node) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        return bounds;
    }

    private static CharSequence text(AccessibilityNodeInfo node) {
        return node == null ? "" : string(node.getText());
    }

    private static CharSequence string(CharSequence value) {
        return value == null ? "" : value;
    }

    private void await(long timeoutMs, BooleanSupplier ready) {
        long until = SystemClock.elapsedRealtime() + timeoutMs;
        while (true) {
            guard();
            if (ready.getAsBoolean()) return;
            require(SystemClock.elapsedRealtime() < until);
            SystemClock.sleep(100);
        }
    }

    private void settle() {
        try {
            ui.waitForIdle(300, 3_000);
        } catch (TimeoutException busy) {
            // Unrelated windows may keep changing. Every caller checks the state it needs.
        }
    }

    private static void require(boolean pass) {
        if (!pass) throw new AssertionError();
    }
}
