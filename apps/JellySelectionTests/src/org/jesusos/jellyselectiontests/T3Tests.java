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
import android.os.LocaleList;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Drives T3 Code's thread list on this phone. The host opens it before each phase, with the power
 * button or from the launcher. Every phase needs the list, not an open thread, and ends on it.
 *
 * <ul>
 *   <li>{@code t3_ready} requires a connection and no threads.
 *   <li>{@code t3_create} creates one blank thread with the given title.
 *   <li>{@code t3_verify} finds and reopens that thread after a restart. It never creates one.
 * </ul>
 *
 * <p>This never signs in, sends a message or reconnects after an error. A failure reports only the
 * line and one of the fixed codes assigned to {@link #stage}, never any text from the screen.
 */
public final class T3Tests extends Instrumentation {
    private static final String SELF = "org.jesusos.jellyselectiontests";
    private static final String APP = "org.jesusos.assistant";
    private static final Set<String> PHASES =
            Set.of("t3_home", "t3_ready", "t3_create", "t3_verify");

    /** The only controls this may press, besides the row with the given title. */
    private static final Set<String> BUTTONS = Set.of("t3_new", "t3_new_create", "t3_back");

    /** Failures in these helpers report their caller's line. */
    private static final Set<String> HELPERS = Set.of("require", "await", "tap");

    // T3 Code waits up to 50 seconds for a reply. The host allows 90 seconds for a phase.
    private static final long CONNECT_MS = 145_000;
    private static final long PHASE_MS = 390_000;

    // Keep these the same as JesusAssistant's strings. Everything else is matched by ID.
    private static final String HEADING = "T3 Code";
    private static final String THIS_PHONE = "This phone";
    private static final String NO_THREADS = "No threads yet. Tap New thread to create one.";
    private static final String NO_MESSAGES = "No messages in this thread yet.";

    /** The start of each error message, then its code. */
    private static final String[][] ERRORS = {
        {"T3 Code isn\u2019t installed or ready on this phone.", "error_missing"},
        {"Couldn\u2019t connect to T3 Code on this phone.", "error_connect"},
        {"T3 Code on this phone didn\u2019t answer in time.", "error_timeout"},
        {"Android blocked access to T3 Code on this phone.", "error_blocked"},
        {"T3 Code sent an answer this app can\u2019t read.", "error_response"},
        {"T3 Code on this phone couldn\u2019t finish this.", "error_failed"},
    };

    private String phase;
    private String title;
    private String stage = "setup";
    private UiAutomation ui;
    private UserManager users;
    private KeyguardManager lock;
    private long deadline;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        if (arguments != null) {
            phase = arguments.getString("phase");
            title = arguments.getString("title");
        }
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            deadline = SystemClock.elapsedRealtime() + PHASE_MS;
            setUp();
            if ("t3_home".equals(phase)) {
                fromHome();
                ready();
            } else if ("t3_ready".equals(phase)) ready();
            else if ("t3_create".equals(phase)) create();
            else verify();
            result.putString("passed", phase);
            result.putString("result", "PASS");
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return the screen contents or exception messages.
            int line = 0;
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (getClass().getName().equals(frame.getClassName())
                        && !HELPERS.contains(frame.getMethodName())) {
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

    /** Use only the visible workspace icon, never an app drawer or a search result. */
    private void fromHome() {
        stage = "home_missing";
        String launcher = "com.android.launcher3";
        await(8_000, () -> launcher.equals(activePackage()));
        settle();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        require(root != null);
        AccessibilityNodeInfo icon = null;
        for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(HEADING)) {
            if (!node.isVisibleToUser()
                    || !node.isClickable()
                    || !launcher.contentEquals(node.getPackageName())
                    || !HEADING.equals(text(node))) continue;
            require(icon == null);
            icon = node;
        }
        require(icon != null);
        stage = "home_workspace";
        AccessibilityNodeInfo ancestor = icon.getParent();
        for (int i = 0; i < 20 && ancestor != null; i++) {
            if ((launcher + ":id/workspace").equals(ancestor.getViewIdResourceName())) {
                guard();
                require(
                        launcher.equals(activePackage())
                                && icon.refresh()
                                && icon.isVisibleToUser()
                                && HEADING.equals(text(icon)));
                require(icon.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                return;
            }
            ancestor = ancestor.getParent();
        }
        throw new AssertionError();
    }

    private void ready() {
        awaitList();
        // Verify a reachable entry point only. Never enter a sign-in screen in a smoke run.
        stage = "provider_entry";
        AccessibilityNodeInfo provider = node("t3_provider_sign_in");
        require(
                provider != null
                        && provider.isEnabled()
                        && provider.isClickable()
                        && provider.isVisibleToUser()
                        && "Sign in to OpenAI".equals(text(provider)));
        stage = "not_empty";
        require(has("t3_threads_empty", NO_THREADS));
        do {
            require(rows().isEmpty());
        } while (scroll(true));
        require(listShows());
    }

    private void create() {
        awaitList();
        stage = "title_exists";
        do {
            for (AccessibilityNodeInfo row : rows()) require(!title.equals(rowTitle(row)));
        } while (scroll(true));

        stage = "new_thread";
        tap("t3_new");
        await(
                6_000,
                () -> {
                    AccessibilityNodeInfo field = node("t3_new_title");
                    return usable(field) && field.isEditable();
                });
        settle();
        AccessibilityNodeInfo field = node("t3_new_title");
        guard();
        // Never add to a title that was already typed.
        require(usable(field) && (field.isShowingHintText() || text(field).isEmpty()));
        Bundle value = new Bundle();
        value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, title);
        require(field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value));
        await(6_000, () -> has("t3_new_title", title));
        tap("t3_new_create");

        checkBlankThread();
        returnToList();
    }

    private void verify() {
        awaitList();
        stage = "thread_missing";
        AccessibilityNodeInfo row = findRow();
        while (row == null) {
            require(scroll(true));
            row = findRow();
        }
        stage = "open_thread";
        touch(row);
        checkBlankThread();
        returnToList();
    }

    /** Waits for the connected list, then scrolls to its top and checks where threads run. */
    private void awaitList() {
        stage = "not_open";
        await(
                CONNECT_MS,
                () -> {
                    if (!APP.equals(activePackage()) || node("t3_root") == null) {
                        stage = "not_open";
                        return false;
                    }
                    failOnError();
                    stage = node("t3_back") == null ? "not_connected" : "not_on_list";
                    return listShows();
                });
        settle();
        stage = "list_scroll";
        for (int page = 0; scroll(false); page++) require(page < 100);
        stage = "wrong_target";
        AccessibilityNodeInfo phone = node("t3_this_phone");
        require(phone != null && phone.isChecked() && THIS_PHONE.equals(text(phone)));
        // This says "Not loaded yet" until the first reply.
        require(has("t3_project", THIS_PHONE));
        require(listShows());
    }

    /** T3 Code enables this button only after a reply, while nothing is running. */
    private boolean listShows() {
        AccessibilityNodeInfo create = node("t3_new");
        return APP.equals(activePackage())
                && has("t3_heading", HEADING)
                && node("t3_threads") != null
                && usable(create)
                && create.isClickable()
                && node("t3_new_title") == null
                && node("t3_back") == null
                && node("t3_messages") == null
                && node("t3_status") == null
                && node("t3_error") == null
                && node("t3_reconnect") == null;
    }

    /** Waits for the thread with this title to open, and requires it to have no messages. */
    private void checkBlankThread() {
        stage = "thread_not_open";
        await(
                "t3_create".equals(phase) ? 215_000 : CONNECT_MS,
                () -> {
                    failOnError();
                    return threadShows();
                });
        settle();
        stage = "not_blank";
        boolean empty = false;
        for (AccessibilityNodeInfo node : tree(node("t3_messages"))) {
            require(!isId(node, "t3_row_label") && !isId(node, "t3_row_text"));
            empty |= NO_MESSAGES.equals(text(node)) && node.isVisibleToUser();
        }
        require(empty);
        require(threadShows());
    }

    private boolean threadShows() {
        return APP.equals(activePackage())
                && has("t3_heading", title)
                && usable(node("t3_back"))
                && node("t3_messages") != null
                && node("t3_threads") == null
                && node("t3_new") == null
                && node("t3_new_title") == null
                && node("t3_status") == null
                && node("t3_error") == null;
    }

    /** Goes back, which reloads the list, and requires exactly one thread with this title. */
    private void returnToList() {
        stage = "back";
        tap("t3_back");
        awaitList();
        stage = "list_rows";
        // The reload gave every row its position, so rows seen on two pages count once.
        TreeMap<Integer, String> seen = new TreeMap<>();
        do {
            for (AccessibilityNodeInfo row : rows()) {
                AccessibilityNodeInfo.CollectionItemInfo item = row.getCollectionItemInfo();
                String name = rowTitle(row);
                require(item != null && !name.isEmpty());
                String before = seen.put(item.getRowIndex(), name);
                require(before == null || before.equals(name));
            }
        } while (scroll(true));
        // The list's header has position 0. A gap means that a row was missed.
        require(!seen.isEmpty() && seen.firstKey() == 1 && seen.lastKey() == seen.size());
        int matches = 0;
        for (String name : seen.values()) if (title.equals(name)) matches++;
        stage = matches == 0 ? "thread_missing" : "thread_duplicate";
        require(matches == 1);
        stage = "list_changed";
        require(listShows());
    }

    /** Stops at once on an error, which stays until someone reconnects. */
    private void failOnError() {
        AccessibilityNodeInfo error = node("t3_error");
        if (error == null) return;
        stage = "error_unknown";
        for (String[] known : ERRORS) if (text(error).startsWith(known[0])) stage = known[1];
        throw new AssertionError();
    }

    /** The thread rows on this page, including any that are partly out of view. */
    private List<AccessibilityNodeInfo> rows() {
        AccessibilityNodeInfo list = node("t3_threads");
        require(list != null);
        List<AccessibilityNodeInfo> rows = new ArrayList<>();
        for (int i = 0; i < list.getChildCount(); i++) {
            AccessibilityNodeInfo row = list.getChild(i);
            require(row != null);
            if (rowText(row) != null) rows.add(row);
        }
        return rows;
    }

    private AccessibilityNodeInfo rowText(AccessibilityNodeInfo row) {
        for (AccessibilityNodeInfo node : tree(row)) if (isId(node, "t3_row_text")) return node;
        return null;
    }

    private String rowTitle(AccessibilityNodeInfo row) {
        return text(rowText(row));
    }

    /** Returns the one row on this page with this title, or null if it can't be touched yet. */
    private AccessibilityNodeInfo findRow() {
        AccessibilityNodeInfo found = null;
        for (AccessibilityNodeInfo row : rows()) {
            if (!title.equals(rowTitle(row))) continue;
            require(found == null);
            found = row;
        }
        return found != null && found.isVisibleToUser() && bounds(found).height() >= 40
                ? found
                : null;
    }

    /** Moves the thread list by one page. Returns false at the end. */
    private boolean scroll(boolean down) {
        AccessibilityNodeInfo list = node("t3_threads");
        guard();
        require(list != null && APP.equals(activePackage()));
        AccessibilityNodeInfo.AccessibilityAction action =
                down
                        ? AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD
                        : AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD;
        if (!list.getActionList().contains(action)) return false;
        require(list.performAction(action.getId()));
        // The list animates for 200 ms.
        SystemClock.sleep(300);
        settle();
        return true;
    }

    private void setUp() throws Exception {
        require(phase != null && PHASES.contains(phase));
        // The host may pass the title to every phase.
        require(title == null ? "t3_ready".equals(phase) : title.matches("Parcel[0-9]{8}"));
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
        LocaleList locales = self.getResources().getConfiguration().getLocales();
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

    /** Clicks one allowed button by ID. Only {@code t3_create} may create a thread. */
    private void tap(String id) {
        require(BUTTONS.contains(id));
        require("t3_back".equals(id) || "t3_create".equals(phase));
        await(6_000, () -> usable(node(id)));
        settle();
        AccessibilityNodeInfo button = node(id);
        guard();
        require(usable(button) && button.isClickable() && APP.equals(activePackage()));
        require(button.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    /**
     * Touches the center of a row. A list that loaded before this test connected doesn't offer
     * accessibility clicks on its rows.
     */
    private void touch(AccessibilityNodeInfo row) {
        guard();
        require(listShows() && row.refresh() && row.isVisibleToUser() && focused(row));
        require(title.equals(rowTitle(row)));
        Rect bounds = bounds(row);
        require(bounds.height() >= 40 && uncovered(row, bounds));
        long down = SystemClock.uptimeMillis();
        inject(down, MotionEvent.ACTION_DOWN, bounds);
        SystemClock.sleep(50);
        inject(down, MotionEvent.ACTION_UP, bounds);
    }

    private void inject(long down, int action, Rect bounds) {
        MotionEvent event =
                MotionEvent.obtain(
                        down,
                        SystemClock.uptimeMillis(),
                        action,
                        bounds.centerX(),
                        bounds.centerY(),
                        0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            require(ui.injectInputEvent(event, true));
        } finally {
            event.recycle();
        }
    }

    /** Requires the row's own window to be the top one at the center. Windows come top first. */
    private boolean uncovered(AccessibilityNodeInfo node, Rect bounds) {
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            Region region = new Region();
            window.getRegionInScreen(region);
            if (region.contains(bounds.centerX(), bounds.centerY()))
                return window.getId() == node.getWindowId();
        }
        return false;
    }

    private static Rect bounds(AccessibilityNodeInfo node) {
        Rect bounds = new Rect();
        node.getBoundsInScreen(bounds);
        return bounds;
    }

    private static boolean usable(AccessibilityNodeInfo node) {
        return node != null && node.isVisibleToUser() && node.isEnabled() && focused(node);
    }

    private static boolean focused(AccessibilityNodeInfo node) {
        AccessibilityWindowInfo window = node.getWindow();
        return window != null && window.isFocused();
    }

    private boolean has(String id, String expected) {
        return expected.equals(text(node(id)));
    }

    /** Returns the assistant's one node with this ID, or null. Views that are gone have no node. */
    private AccessibilityNodeInfo node(String id) {
        ui.clearCache();
        AccessibilityNodeInfo found = null;
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !APP.contentEquals(string(root.getPackageName()))) continue;
            for (AccessibilityNodeInfo node : tree(root)) {
                if (!isId(node, id)) continue;
                require(found == null && APP.contentEquals(string(node.getPackageName())));
                found = node;
            }
        }
        return found;
    }

    private static boolean isId(AccessibilityNodeInfo node, String id) {
        return (APP + ":id/" + id).equals(node.getViewIdResourceName());
    }

    /** The node and everything under it. */
    private static List<AccessibilityNodeInfo> tree(AccessibilityNodeInfo root) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        if (root != null) nodes.add(root);
        for (int i = 0; i < nodes.size(); i++) {
            require(i < 500);
            AccessibilityNodeInfo node = nodes.get(i);
            for (int child = 0; child < node.getChildCount(); child++) {
                AccessibilityNodeInfo next = node.getChild(child);
                if (next != null) nodes.add(next);
            }
        }
        return nodes;
    }

    private String activePackage() {
        ui.clearCache();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        return root == null ? null : string(root.getPackageName()).toString();
    }

    private static String text(AccessibilityNodeInfo node) {
        return node == null ? "" : string(node.getText()).toString();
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
