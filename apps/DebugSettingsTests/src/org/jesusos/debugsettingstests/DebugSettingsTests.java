package org.jesusos.debugsettingstests;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.concurrent.TimeoutException;

/** UI-only opt-in and cleanup for one disposable JesusOS emulator. */
public final class DebugSettingsTests extends Instrumentation {
    private static final String SETTINGS = "com.android.settings";
    private static final String HOME = "com.android.launcher3";
    private static final String ABOUT = "About emulated device";
    private static final String ID = SETTINGS + ":id/";
    private static final String BUILD = "Build number";
    private static final String DEBUG = "Rooted debugging";

    private String action;
    private String developer;
    private String stage = "setup";
    private UiAutomation ui;
    private UserManager users;
    private KeyguardManager lock;
    private int window;
    private long deadline;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        if (arguments != null) {
            action = arguments.getString("action");
            developer = arguments.getString("developer");
        }
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            deadline = SystemClock.elapsedRealtime() + 50_000;
            boolean enable = "enable".equals(action);
            require(enable || "disable".equals(action) || "verify_off".equals(action));
            require("enabled".equals(developer) || (enable && "disabled".equals(developer)));
            setUp();
            if ("disabled".equals(developer)) enableDeveloperOptions();

            stage = "open_developer";
            open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            stage = "find_debug";
            AccessibilityNodeInfo row = findRow(DEBUG);
            stage = "check_initial";
            boolean disable = "disable".equals(action);
            require(checked(row) == disable);
            // A failed enable can leave the host uncertain. Never disable a switch
            // that this fresh test installation did not first observe as off.
            var receipt = getTargetContext().getSharedPreferences("initial", Context.MODE_PRIVATE);
            if (enable) require(receipt.edit().putBoolean("off", true).commit());
            if (disable) require(receipt.getBoolean("off", false));
            if (enable || disable) {
                stage = "toggle";
                click(row);
            }
            // Disabling restarts adbd, which owns the UI automation connection.
            // Only a separate, read-only invocation can confirm the final state.
            if (enable) {
                stage = "reopen";
                settle();
                // Settings may briefly have no accessibility windows after the
                // toggle. Wait only for the same window before read-only verification.
                long until = SystemClock.elapsedRealtime() + 1_500;
                while (!hasGuardedWindow()) {
                    require(SystemClock.elapsedRealtime() < until);
                    SystemClock.sleep(100);
                }
                AccessibilityNodeInfo root = ui.getRootInActiveWindow();
                require(
                        root != null
                                && root.getWindowId() == window
                                && SETTINGS.contentEquals(root.getPackageName()));
                open(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
                stage = "verify";
                require(checked(findRow(DEBUG)));
            }
            result.putString("action", action);
            result.putString("rooted_debugging", enable ? "on" : disable ? "requested" : "off");
            result.putString("result", "PASS");
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return the screen contents, intent extras or exception messages.
            int line = 0;
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (getClass().getName().equals(frame.getClassName())
                        && !"require".equals(frame.getMethodName())) {
                    line = Math.max(0, frame.getLineNumber());
                    break;
                }
            }
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            result.putInt("line", line);
        }
        try {
            finish(code, result);
        } catch (RuntimeException lost) {
            // UiAutomation marks itself disconnected before calling the dead bridge.
            // Finish the cancelled instrumentation once, never retry the click.
            if (!"disable".equals(action)
                    || !(lost.getCause() instanceof android.os.DeadObjectException)) throw lost;
            finish(Activity.RESULT_CANCELED, new Bundle());
        }
    }

    private void setUp() throws Exception {
        Context self = getTargetContext();
        require("org.jesusos.debugsettingstests".equals(self.getPackageName()));
        require((self.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        require(Build.VERSION.SDK_INT == 37 && "userdebug".equals(Build.TYPE));
        require("lineage_sdk_phone_x86_64".equals(Build.PRODUCT));
        require(
                "JesusOS Android SDK built for x86_64".equals(Build.MODEL)
                        || "LineageOS Android SDK built for x86_64".equals(Build.MODEL));
        require("emu64x".equals(Build.DEVICE) && "x86_64".equals(Build.SUPPORTED_ABIS[0]));
        ApplicationInfo settings = self.getPackageManager().getApplicationInfo(SETTINGS, 0);
        require((settings.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
        users = self.getSystemService(UserManager.class);
        lock = self.getSystemService(KeyguardManager.class);
        guard();
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags |=
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        ui.setServiceInfo(info);
        ui.waitForIdle(300, 5_000);
        AccessibilityNodeInfo home = ui.getRootInActiveWindow();
        require(home != null && HOME.contentEquals(home.getPackageName()));
        window = home.getWindowId();
    }

    private void guard() {
        require(SystemClock.elapsedRealtime() < deadline);
        require(users.isSystemUser() && users.isUserForeground() && users.isUserUnlocked());
        require(
                users.isAdminUser()
                        && !users.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES));
        require(!lock.isKeyguardLocked() && !lock.isDeviceLocked());
        require(!lock.isKeyguardSecure() && !lock.isDeviceSecure());
        var locales = getTargetContext().getResources().getConfiguration().getLocales();
        require("en".equals(locales.get(0).getLanguage()));
    }

    private void guardWindow() {
        require(hasGuardedWindow());
    }

    private boolean hasGuardedWindow() {
        guard();
        int apps = 0;
        for (AccessibilityWindowInfo w : ui.getWindows()) {
            if (w.getType() == AccessibilityWindowInfo.TYPE_APPLICATION) {
                require(w.getId() == window && w.isActive() && w.isFocused());
                apps++;
            } else {
                require(!w.isActive() && !w.isFocused());
            }
        }
        require(apps <= 1);
        return apps == 1;
    }

    private void open(String intent) throws TimeoutException {
        guardWindow();
        int flags = Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK;
        getTargetContext().startActivity(new Intent(intent).setPackage(SETTINGS).addFlags(flags));
        // Require a newly created Settings window, even for verification of the same page.
        long until = SystemClock.elapsedRealtime() + 10_000;
        while (SystemClock.elapsedRealtime() < until) {
            SystemClock.sleep(150);
            AccessibilityNodeInfo root = ui.getRootInActiveWindow();
            if (root == null || root.getWindowId() == window) continue;
            if (HOME.contentEquals(root.getPackageName())) continue;
            require(SETTINGS.contentEquals(root.getPackageName()));
            if (unique(root, ID + "recycler_view", null) == null) continue;
            window = root.getWindowId();
            settle();
            guardWindow();
            return;
        }
        throw new AssertionError();
    }

    private void settle() throws TimeoutException {
        // A scroll or click can return before the first accessibility event is delivered.
        SystemClock.sleep(150);
        ui.waitForIdle(400, 5_000);
    }

    private void enableDeveloperOptions() throws TimeoutException {
        stage = "open_about";
        open(Settings.ACTION_DEVICE_INFO_SETTINGS);
        stage = "find_build";
        AccessibilityNodeInfo row = findRow(BUILD);
        stage = "tap_build";
        for (int i = 0; i < 6; i++) {
            click(row);
            SystemClock.sleep(150);
            row = findRow(BUILD);
        }
        // A lock prompt, policy denial or missed tap must never lead to opening the developer page.
        AccessibilityNodeInfo last = row;
        ui.executeAndWaitForEvent(
                () -> click(last),
                event ->
                        event.getEventType() == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED
                                && SETTINGS.contentEquals(event.getPackageName())
                                && "android.widget.Toast".contentEquals(event.getClassName())
                                && event.getText().stream()
                                        .anyMatch(
                                                "You have enabled development settings!"
                                                        ::contentEquals),
                8_000);
    }

    private AccessibilityNodeInfo findRow(String title) throws TimeoutException {
        boolean about = BUILD.equals(title);
        boolean waitedForScroll = false;
        for (int page = 0; page < 12; page++) {
            guardWindow();
            AccessibilityNodeInfo root = ui.getRootInActiveWindow();
            require(
                    root != null
                            && root.getWindowId() == window
                            && SETTINGS.contentEquals(root.getPackageName()));
            if (about) {
                require(
                        root.findAccessibilityNodeInfosByText(ABOUT).stream()
                                .anyMatch(
                                        node ->
                                                TextUtils.equals(ABOUT, node.getText())
                                                        || TextUtils.equals(
                                                                ABOUT,
                                                                node.getContentDescription())));
            } else {
                AccessibilityNodeInfo bar = unique(root, ID + "switch_bar", null);
                require(
                        bar != null
                                && unique(bar, ID + "switch_text", "Use developer options")
                                        != null);
                AccessibilityNodeInfo master = unique(bar, "android:id/switch_widget", null);
                require(master != null && master.isCheckable() && master.isChecked());
            }
            AccessibilityNodeInfo list = unique(root, ID + "recycler_view", null);
            require(list != null);
            AccessibilityNodeInfo row = unique(list, "android:id/title", title);
            boolean accepted;
            if (row != null) {
                while (!row.isClickable()) {
                    row = row.getParent();
                    require(row != null && !row.equals(list));
                }
                String summary = about ? Build.DISPLAY : "Allow running Android debugging as root";
                AccessibilityNodeInfo detail = unique(row, "android:id/summary", null);
                if (detail != null) {
                    require(summary.contentEquals(detail.getText()));
                    require(row.isVisibleToUser() && row.isEnabled());
                    return row;
                }
                accepted = perform(row, AccessibilityAction.ACTION_SHOW_ON_SCREEN.getId());
            } else {
                // About can expose the list before its rows are scrollable.
                accepted =
                        list.isScrollable()
                                && perform(list, AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
            }
            // Share one wait between an unavailable and a rejected scroll. The next
            // iteration revalidates the window and screen before using fresh nodes.
            if (!accepted) {
                require(!waitedForScroll);
                waitedForScroll = true;
            }
            settle();
        }
        throw new AssertionError();
    }

    private static AccessibilityNodeInfo unique(
            AccessibilityNodeInfo parent, String id, String text) {
        AccessibilityNodeInfo result = null;
        for (AccessibilityNodeInfo node : parent.findAccessibilityNodeInfosByViewId(id)) {
            if (!node.isVisibleToUser() || (text != null && !text.contentEquals(node.getText())))
                continue;
            require(
                    result == null
                            && SETTINGS.contentEquals(node.getPackageName())
                            && !node.isPassword());
            result = node;
        }
        return result;
    }

    private static boolean checked(AccessibilityNodeInfo row) {
        AccessibilityNodeInfo toggle = unique(row, ID + "switchWidget", null);
        require(toggle != null && toggle.isEnabled() && toggle.isCheckable());
        return toggle.isChecked();
    }

    private void click(AccessibilityNodeInfo node) {
        require(perform(node, AccessibilityNodeInfo.ACTION_CLICK));
    }

    private boolean perform(AccessibilityNodeInfo node, int operation) {
        guardWindow();
        require(node.getWindowId() == window && SETTINGS.contentEquals(node.getPackageName()));
        require(node.isVisibleToUser() && node.isEnabled() && !node.isPassword());
        return node.performAction(operation);
    }

    private static void require(boolean pass) {
        if (!pass) throw new AssertionError();
    }
}
