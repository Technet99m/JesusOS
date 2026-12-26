package org.jesusos.paneltests;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.List;

/**
 * UI-only acceptance checks on a fresh, unlocked, English Android emulator, across a real reboot.
 */
public final class PanelTests extends Instrumentation {
    private static final String APP = "org.jesusos.assistant";
    private static final String FIRST = "First synthetic draft includes /time";
    private static final String SECOND = "Second unsent draft";
    private static final String OFFLINE =
            "Saved on this phone. No model is connected. This request hasn’t run.";
    private static final String STOPPED = "Stopped. Your draft is saved on this phone.";

    private UiAutomation ui;
    private KeyguardManager keyguard;
    private String phase;
    private String stage = "setup";
    private long deadline;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        phase = arguments == null ? null : arguments.getString("phase");
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            deadline = SystemClock.elapsedRealtime() + 60_000;
            require("before".equals(phase) || "after".equals(phase));
            result.putString("phase", phase);
            Context self = getTargetContext();
            require("org.jesusos.paneltests".equals(self.getPackageName()));
            require((self.getApplicationInfo().flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
            require("ranchu".equals(Build.HARDWARE) || "goldfish".equals(Build.HARDWARE));
            keyguard = self.getSystemService(KeyguardManager.class);
            require(!keyguard.isKeyguardLocked());
            ApplicationInfo app =
                    self.getPackageManager()
                            .getApplicationInfo(APP, PackageManager.ApplicationInfoFlags.of(0));
            require((app.flags & ApplicationInfo.FLAG_TEST_ONLY) == 0);

            stage = "boot_marker";
            int boot =
                    Settings.Global.getInt(
                            self.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
            require(boot >= 0);
            SharedPreferences marker = self.getSharedPreferences("reboot", Context.MODE_PRIVATE);
            if ("before".equals(phase)) {
                require(marker.getAll().isEmpty());
            } else {
                int earlier = marker.getInt("boot", -1);
                require(earlier >= 0 && earlier < boot && marker.contains("history"));
            }

            stage = "launch";
            ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
            AccessibilityServiceInfo info = ui.getServiceInfo();
            info.packageNames = new String[] {APP};
            info.flags |= AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS;
            ui.setServiceInfo(info);
            self.startActivity(
                    new Intent(Intent.ACTION_ASSIST)
                            .setClassName(APP, APP + ".AssistActivity")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));

            if ("before".equals(phase)) {
                String history = before();
                stage = "save_marker";
                require(marker.edit().putInt("boot", boot).putString("history", history).commit());
                result.putString("passed", "offline,stop,retry,threads,cancel,approve,pending");
            } else {
                after(marker.getString("history", ""));
                stage = "clear_marker";
                require(marker.edit().clear().commit());
                result.putString("passed", "reboot,drafts,history,no_replay");
            }
        } catch (RuntimeException | AssertionError | PackageManager.NameNotFoundException failure) {
            // Keep UI contents, clock readings and exception details out of the result stream.
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            finish(Activity.RESULT_CANCELED, result);
            return;
        }
        result.putString("result", "PASS");
        finish(Activity.RESULT_OK, result);
    }

    private String before() {
        stage = "fresh";
        blankThread(1);
        stage = "offline";
        enter(FIRST);
        tap("send", "Save offline");
        offline();
        stage = "stop";
        tap("stop", "Stop");
        stopped(FIRST);
        stage = "retry";
        tap("send", "Retry");
        offline();

        stage = "second_thread";
        tap("new_thread", "New thread");
        blankThread(2);
        enter("/time");
        stage = "cancel";
        review(2, "Review");
        tap("stop", "Stop");
        stopped("/time");
        stage = "approve";
        review(2, "Retry");
        tap("approve", "Run once");
        await("draft", "");
        String history = value(await("history", null));
        require(
                history.startsWith("/time")
                        && history.contains("·")
                        && !history.contains("\n")
                        && history.lastIndexOf("/time") == 0);
        absent("approve");
        enter(SECOND);

        stage = "first_draft";
        select(1);
        offline();
        stage = "second_draft";
        select(2);
        checkHistory(history);
        stage = "pending";
        tap("new_thread", "New thread");
        blankThread(3);
        tap("time", "/time");
        await("draft", "/time");
        review(3, "Review");
        // Deliberately leave this request unapproved when the host reboots the emulator.
        return history;
    }

    private void after(String history) {
        stage = "restored_selection";
        await("threads", "Thread 3");
        stopped("/time");
        stage = "restored_first";
        select(1);
        offline();
        stage = "restored_second";
        select(2);
        checkHistory(history);
        stage = "no_replay";
        select(3);
        stopped("/time");
        tap("close", null);
    }

    private void blankThread(int id) {
        await("threads", "Thread " + id);
        await("draft", "");
        absent("history");
        absent("approve");
    }

    private void offline() {
        await("status", OFFLINE);
        await("draft", FIRST);
        await("send", "Retry");
        absent("history");
        absent("approve");
    }

    private void stopped(String draft) {
        await("status", STOPPED);
        await("draft", draft);
        await("send", "Retry");
        absent("history");
        absent("approve");
        absent("stop");
    }

    private void review(int id, String button) {
        tap("send", button);
        await("status", "Read the device clock once and save the time in thread " + id + "?");
        await("approve", "Run once");
        absent("history");
    }

    private void checkHistory(String history) {
        await("draft", SECOND);
        await("history", history);
        await("send", "Save offline");
        absent("approve");
    }

    private void select(int id) {
        tap("threads", null);
        // The popup's dynamic framework rows have no application IDs. Match an exact label
        // and only ascend within this app to its clickable list item.
        String label = "Thread " + id;
        AccessibilityNodeInfo row = await(null, label);
        while (!row.isClickable()) {
            row = row.getParent();
            require(ours(row));
        }
        click(row);
        await("threads", label);
    }

    private void enter(String text) {
        AccessibilityNodeInfo node = await("draft", null);
        require(node.isEditable() && node.isEnabled() && !keyguard.isKeyguardLocked());
        Bundle args = new Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        require(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
        await("draft", text);
    }

    private void tap(String id, String label) {
        click(await(id, label));
    }

    private void click(AccessibilityNodeInfo node) {
        require(
                !keyguard.isKeyguardLocked()
                        && node.isVisibleToUser()
                        && node.isEnabled()
                        && node.isClickable());
        require(node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private static boolean ours(AccessibilityNodeInfo node) {
        return node != null && APP.contentEquals(node.getPackageName()) && !node.isPassword();
    }

    private static String value(AccessibilityNodeInfo node) {
        return node.isShowingHintText() || node.getText() == null ? "" : node.getText().toString();
    }

    private AccessibilityNodeInfo root() {
        require(!keyguard.isKeyguardLocked() && SystemClock.elapsedRealtime() < deadline);
        if (Build.VERSION.SDK_INT >= 34) ui.clearCache();
        return ui.getRootInActiveWindow();
    }

    private void absent(String id) {
        AccessibilityNodeInfo root = root();
        require(
                ours(root)
                        && !root.findAccessibilityNodeInfosByViewId(APP + ":id/draft").isEmpty());
        require(root.findAccessibilityNodeInfosByViewId(APP + ":id/" + id).isEmpty());
    }

    private AccessibilityNodeInfo await(String id, String expected) {
        long until = SystemClock.elapsedRealtime() + 6_000;
        do {
            AccessibilityNodeInfo root = root();
            if (ours(root)) {
                List<AccessibilityNodeInfo> nodes =
                        id == null
                                ? root.findAccessibilityNodeInfosByText(expected)
                                : root.findAccessibilityNodeInfosByViewId(APP + ":id/" + id);
                for (AccessibilityNodeInfo node : nodes) {
                    if (!ours(node) || (expected != null && !value(node).equals(expected)))
                        continue;
                    if (node.isVisibleToUser()) return node;
                    node.performAction(
                            AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN
                                    .getId());
                }
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        throw new AssertionError();
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
