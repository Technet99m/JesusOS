package org.jesusos.jellyselectiontests;

import android.accessibilityservice.AccessibilityService;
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
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Checks the signed-out Agents launcher and WebView, or a separate empty gesture prompt. Never
 * types, sends, signs in or presses a web control. Failures report only a fixed stage and line
 * number.
 */
public final class T3Tests extends Instrumentation {
    private static final String SELF = "org.jesusos.jellyselectiontests";
    private static final String APP = "org.jesusos.assistant";
    private static final String LAUNCHER = "com.android.launcher3";
    private static final String MOBILE = "org.jesusos.mobile";
    private static final Set<String> PHASES = Set.of("t3_home", "t3_first", "t3_ready", "t3_web");

    /** Failures in these helpers report their caller's line. */
    private static final Set<String> HELPERS = Set.of("require", "await");

    // Starting the web session and loading the page may each take over a minute.
    private static final long CONNECT_MS = 240_000;
    // The host allows 405 seconds for a phase.
    private static final long PHASE_MS = 390_000;

    // Keep these the same as JesusAssistant's strings.
    private static final String APP_NAME = "T3 Code";
    private static final String THIS_PHONE = "This phone";
    private static final String SIGN_IN = "Sign in";

    /** The start of each error message, then its code. */
    private static final String[][] ERRORS = {
        {"The service on this phone isn\u2019t answering.", "error_connect"},
        {"The service on this phone didn\u2019t pass a security check.", "error_blocked"},
    };

    // Text of the pinned web client. The placeholder and the settings button show only while no
    // provider is signed in, and the heading only in a new thread without messages.
    private static final String WEB_HEADING = "What should we build?";
    private static final String WEB_PLACEHOLDER = "Enable a provider in Settings to send a message";
    private static final String WEB_PROVIDER = "Open provider settings";
    private static final String WEB_MODE = "Supervised";

    private static final String WEB_VIEW = "android.webkit.WebView";

    private String phase, client;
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
            client = arguments.getString("client");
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
            if (PHASES.contains(phase)) {
                checkClient();
            } else {
                deadline = SystemClock.elapsedRealtime() + 35_000;
                stage = phase;
                String origin =
                        "prompt_parcel".equals(phase)
                                ? SELF
                                : "prompt_home".equals(phase) ? LAUNCHER : "com.android.settings";
                new ReplyPrompt(ui, this::guard).check(origin);
            }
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

    private void checkClient() {
        boolean home = "t3_home".equals(phase);
        if (home) fromHome();
        if (home || "t3_first".equals(phase)) skipSignIn();
        if ("t3_web".equals(phase)) openWeb();
        ready(CONNECT_MS, 2);
        if (home) {
            guard();
            stage = "return_home";
            require(("native".equals(client) ? MOBILE : APP).equals(activePackage()));
            require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME));
            fromHome();
            // The upstream reconnect banner is suppressed for the first two seconds.
            ready(30_000, 6);
        }
    }

    /** Exercise the assistant's real web rollback entry without disabling the mobile package. */
    private void openWeb() {
        stage = "web_settings";
        await(
                10_000,
                () -> {
                    if (!APP.equals(activePackage()) || node("agents_root") == null) return false;
                    AccessibilityNodeInfo row = node("agents_web");
                    if (row != null && !row.isVisibleToUser())
                        row.performAction(
                                AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN
                                        .getId());
                    return button(row);
                });
        settle();
        AccessibilityNodeInfo row = node("agents_web");
        guard();
        require(
                APP.equals(activePackage())
                        && button(row)
                        && shows(tree(row, false), "Web client"));
        require(row.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    /** The native launcher opens the empty, connected thread list, not a web editor. */
    private boolean clientShows() {
        if ("web".equals(client)) return composerShows();
        stage = "native_missing";
        if (!MOBILE.equals(activePackage())) {
            failOnError();
            return false;
        }
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        if (!usable(root) || !MOBILE.contentEquals(string(root.getPackageName()))) return false;
        List<AccessibilityNodeInfo> page = tree(root, false);
        stage = "native_workspace";
        return shows(page, "History")
                && shows(page, "New thread")
                && shows(page, "No threads yet")
                && !shows(page, "Add environment");
    }

    /** Use only the visible workspace icon, never an app drawer or a search result. */
    private void fromHome() {
        stage = "home_missing";
        await(8_000, () -> LAUNCHER.equals(activePackage()));
        settle();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        require(root != null);
        AccessibilityNodeInfo icon = null;
        for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(APP_NAME)) {
            if (!node.isVisibleToUser()
                    || !node.isClickable()
                    || !LAUNCHER.contentEquals(node.getPackageName())
                    || !APP_NAME.equals(text(node))) continue;
            require(icon == null);
            icon = node;
        }
        require(icon != null);
        stage = "home_workspace";
        AccessibilityNodeInfo ancestor = icon.getParent();
        for (int i = 0; i < 20 && ancestor != null; i++) {
            if ((LAUNCHER + ":id/workspace").equals(ancestor.getViewIdResourceName())) {
                guard();
                require(
                        LAUNCHER.equals(activePackage())
                                && icon.refresh()
                                && icon.isVisibleToUser()
                                && APP_NAME.equals(text(icon)));
                require(icon.performAction(AccessibilityNodeInfo.ACTION_CLICK));
                return;
            }
            ancestor = ancestor.getParent();
        }
        throw new AssertionError();
    }

    /** On a fresh image require the native sign-in offer, then leave the account untouched. */
    private void skipSignIn() {
        stage = "sign_in_cover";
        await(
                CONNECT_MS,
                () -> {
                    String active = activePackage();
                    if (MOBILE.equals(active)) {
                        stage = "sign_in_skipped";
                        throw new AssertionError();
                    }
                    if (!APP.equals(active) || node("t3_cover") == null) return false;
                    failOnError();
                    return button(node("t3_later"));
                });
        AccessibilityNodeInfo signIn = node("t3_provider_sign_in");
        require(button(signIn) && SIGN_IN.equals(text(signIn)));
        AccessibilityNodeInfo later = node("t3_later");
        guard();
        require(
                APP.equals(activePackage())
                        && button(later)
                        && later.refresh()
                        && isId(later, "t3_later")
                        && "Not now".equals(text(later)));
        require(later.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private void ready(long timeoutMs, int seconds) {
        stage = "not_open";
        await(timeoutMs, this::clientShows);
        // The page may still be replaced while T3 Code reconnects.
        for (int i = 0; i < seconds; i++) {
            SystemClock.sleep(1_000);
            settle();
            guard();
            require(clientShows());
        }
    }

    /**
     * Checks that the cover is gone, then checks the page itself. Sets {@link #stage} to what is
     * missing.
     */
    private boolean composerShows() {
        stage = "not_open";
        if (!APP.equals(activePackage()) || node("t3_root") == null) return false;
        failOnError();
        stage = "not_connected";
        if (node("t3_cover") != null || node("t3_status") != null) return false;

        stage = "web_missing";
        AccessibilityNodeInfo content = node("t3_content");
        AccessibilityNodeInfo web = null;
        for (int i = 0; content != null && i < content.getChildCount(); i++) {
            AccessibilityNodeInfo child = content.getChild(i);
            if (!is(child, WEB_VIEW)) continue;
            require(web == null);
            web = child;
        }
        if (!usable(web)) return false;

        // Only nodes inside the WebView count from here on.
        List<AccessibilityNodeInfo> page = tree(web, true);
        stage = "web_reconnecting";
        if (shows(page, "Retry now") || shows(page, "localhost is reconnecting")) return false;
        stage = "web_composer";
        AccessibilityNodeInfo editor = null;
        for (AccessibilityNodeInfo node : page) {
            if (!is(node, "android.widget.EditText") || !node.isVisibleToUser()) continue;
            if (editor != null) return false;
            editor = node;
        }
        if (!usable(editor) || !editor.isEditable()) return false;
        Rect area = bounds(web);
        Rect box = bounds(editor);
        if (box.width() < area.width() / 2 || box.height() < 40 || !area.contains(box))
            return false;
        // An empty editor may report its placeholder as text, as a hint or as a description.
        stage = "web_draft";
        String typed = text(editor).trim();
        if (!typed.isEmpty() && !WEB_PLACEHOLDER.equals(typed)) return false;
        stage = "web_signed_out";
        // Chromium exposes the placeholder as a child TextView on Android 17.
        if (!shows(page, WEB_PLACEHOLDER)
                && !WEB_PLACEHOLDER.equals(typed)
                && !WEB_PLACEHOLDER.contentEquals(string(editor.getHintText()))
                && !WEB_PLACEHOLDER.contentEquals(string(editor.getContentDescription())))
            return false;
        if (!button(webButton(page, WEB_PROVIDER))) return false;
        stage = "web_mode";
        if (!shows(page, WEB_MODE)) return false;
        stage = "web_new_thread";
        if (!shows(page, WEB_HEADING)) return false;
        stage = "web_project";
        return shows(page, THIS_PHONE);
    }

    /** Stops at once on an error, which stays until someone reconnects. */
    private void failOnError() {
        String status = text(node("t3_status"));
        for (String[] known : ERRORS) {
            if (!status.startsWith(known[0])) continue;
            stage = known[1];
            throw new AssertionError();
        }
    }

    /** Returns the page's one visible button with this label, or null. */
    private static AccessibilityNodeInfo webButton(List<AccessibilityNodeInfo> page, String label) {
        AccessibilityNodeInfo found = null;
        for (AccessibilityNodeInfo node : page) {
            if (!is(node, "android.widget.Button")
                    || !node.isVisibleToUser()
                    || !label.equals(label(node))) continue;
            if (found != null) return null;
            found = node;
        }
        return found;
    }

    private static boolean shows(List<AccessibilityNodeInfo> page, String label) {
        for (AccessibilityNodeInfo node : page)
            if (node.isVisibleToUser() && label.equals(label(node))) return true;
        return false;
    }

    /** The web client names icon buttons with aria-label, which may become either property. */
    private static String label(AccessibilityNodeInfo node) {
        String text = text(node).trim();
        return text.isEmpty() ? string(node.getContentDescription()).toString().trim() : text;
    }

    private void setUp() throws Exception {
        require(phase != null);
        if (PHASES.contains(phase)) {
            require("web".equals(client) || ("native".equals(client) && !"t3_web".equals(phase)));
        } else {
            require(
                    client == null
                            && Set.of("prompt_settings", "prompt_home", "prompt_parcel")
                                    .contains(phase));
        }
        Context self = getTargetContext();
        require(SELF.equals(self.getPackageName()));
        require((self.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        require(Build.VERSION.SDK_INT == 37 && "userdebug".equals(Build.TYPE));
        require("lineage_sdk_phone_x86_64".equals(Build.PRODUCT));
        require(
                "JesusOS Android SDK built for x86_64".equals(Build.MODEL)
                        || "LineageOS Android SDK built for x86_64".equals(Build.MODEL));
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

    private static boolean button(AccessibilityNodeInfo node) {
        return usable(node) && node.isClickable();
    }

    private static boolean is(AccessibilityNodeInfo node, String type) {
        return node != null
                && type.contentEquals(string(node.getClassName()))
                && APP.contentEquals(string(node.getPackageName()));
    }

    /** Returns the assistant's one node with this ID, or null. Views that are gone have no node. */
    private AccessibilityNodeInfo node(String id) {
        ui.clearCache();
        AccessibilityNodeInfo found = null;
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !APP.contentEquals(string(root.getPackageName()))) continue;
            for (AccessibilityNodeInfo node : tree(root, false)) {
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

    /** The node and everything under it, without what is inside a WebView unless asked. */
    private static List<AccessibilityNodeInfo> tree(AccessibilityNodeInfo root, boolean web) {
        List<AccessibilityNodeInfo> nodes = new ArrayList<>();
        if (root != null) nodes.add(root);
        for (int i = 0; i < nodes.size(); i++) {
            require(i < 2_000);
            AccessibilityNodeInfo node = nodes.get(i);
            if (!web && is(node, WEB_VIEW)) continue;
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
