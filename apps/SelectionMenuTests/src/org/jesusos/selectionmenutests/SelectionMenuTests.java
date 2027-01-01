package org.jesusos.selectionmenutests;

import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;

/**
 * Checks that an app without package visibility gets the assistant in Android's text selection
 * menu. It only ever discards the preview, so it never creates a draft.
 */
public final class SelectionMenuTests extends Instrumentation {
    private static final String SELF = "org.jesusos.selectionmenutests";
    private static final String APP = "org.jesusos.assistant";
    private static final String LABEL = "Use in Agents";
    private static final String CHOSEN = "Chosen words";
    private static final String PREVIEW = "Shared text:\n> " + CHOSEN;
    // SystemUI renders the menu inside this app's popup window when the system toolbar is enabled.
    private static final String SYSTEM_UI = "com.android.systemui";
    private static final String OPEN_OVERFLOW = "More options";
    private static final String CLOSE_OVERFLOW = "Close overflow";

    private final List<String> passed = new ArrayList<>();
    private String stage = "setup";
    private UiAutomation ui;
    private UserManager users;
    private KeyguardManager lock;
    private long deadline;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            deadline = SystemClock.elapsedRealtime() + 50_000;
            setUp();
            stage = "discovery";
            discover();
            passed.add(stage);

            stage = "launch";
            FieldActivity activity = launch();
            stage = "select";
            select(activity);
            stage = "menu";
            AccessibilityNodeInfo item = findMenuItem();
            passed.add(stage);

            stage = "preview";
            click(item, SELF);
            awaitPreview();
            passed.add(stage);

            stage = "discard";
            AccessibilityNodeInfo discard = shareNode("share_discard");
            require(discard != null && "Discard".contentEquals(text(discard)));
            click(discard, APP);
            await(() -> SELF.equals(activePackage()) && windows(APP).isEmpty());
            passed.add(stage);

            stage = "unchanged";
            settle();
            require(SELF.equals(activePackage()) && windows(APP).isEmpty());
            require(
                    onMain(
                            () ->
                                    FieldActivity.current == activity
                                            && !activity.isFinishing()
                                            && FieldActivity.TEXT.contentEquals(
                                                    activity.field.getText())
                                            && activity.edits == 0));
            passed.add(stage);
            result.putString("passed", String.join(",", passed));
            result.putString("result", "PASS");
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return the screen contents, intent extras or exception messages.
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
        // Also removes a preview left above the field after a failure. The preview stores nothing.
        FieldActivity activity = FieldActivity.current;
        if (activity != null) runOnMainSync(activity::finishAndRemoveTask);
        finish(code, result);
    }

    private void setUp() throws Exception {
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
        var locales = self.getResources().getConfiguration().getLocales();
        require("en".equals(locales.get(0).getLanguage()));
    }

    private void guard() {
        require(SystemClock.elapsedRealtime() < deadline);
        require(users.isSystemUser() && users.isUserForeground() && users.isUserUnlocked());
        require(!lock.isKeyguardLocked() && !lock.isDeviceLocked());
        require(!lock.isKeyguardSecure() && !lock.isDeviceSecure());
    }

    /** Makes the same implicit query as TextView, before this app interacts with the assistant. */
    private void discover() {
        PackageManager packages = getTargetContext().getPackageManager();
        // The runner checks that the calculator exists on the same partition.
        // Both packages use the image's default application signing certificate.
        try {
            packages.getPackageInfo("com.android.calculator2", 0);
            throw new AssertionError();
        } catch (PackageManager.NameNotFoundException hidden) {
            // Expected for an unrelated package on a filtered installation.
        }
        ResolveInfo found = null;
        for (ResolveInfo info :
                packages.queryIntentActivities(
                        new Intent(Intent.ACTION_PROCESS_TEXT).setType("text/plain"), 0)) {
            if (!APP.equals(info.activityInfo.packageName)) continue;
            require(found == null);
            found = info;
        }
        require(found != null);
        ActivityInfo target = found.activityInfo;
        require((APP + ".ShareActivity").equals(target.name));
        require(target.exported && target.permission == null);
        require((target.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0);
        require((target.applicationInfo.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0);
        require(
                "/product/app/JesusAssistant/JesusAssistant.apk"
                        .equals(target.applicationInfo.sourceDir));
        require(LABEL.contentEquals(found.loadLabel(packages)));
    }

    private FieldActivity launch() {
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags |=
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
                        | AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS;
        ui.setServiceInfo(info);
        getTargetContext()
                .startActivity(
                        new Intent(getTargetContext(), FieldActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        await(() -> FieldActivity.current != null && SELF.equals(activePackage()));
        settle();
        return FieldActivity.current;
    }

    /** Selects by character range, as a screen reader does. TextView then opens its own menu. */
    private void select(FieldActivity activity) {
        List<AccessibilityNodeInfo> fields = find(SELF, AccessibilityNodeInfo::isEditable);
        require(fields.size() == 1);
        AccessibilityNodeInfo field = fields.get(0);
        require(SELF.contentEquals(field.getPackageName()) && field.isFocused());
        require(FieldActivity.TEXT.contentEquals(text(field)));
        int start = FieldActivity.TEXT.indexOf(CHOSEN);
        Bundle range = new Bundle();
        range.putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, start);
        range.putInt(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, start + CHOSEN.length());
        guard();
        require(field.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, range));
        settle();
        require(
                onMain(
                        () ->
                                activity.field.getSelectionStart() == start
                                        && activity.field.getSelectionEnd()
                                                == start + CHOSEN.length()));
    }

    /** Finds the assistant's item, opening and scrolling the menu's overflow list if needed. */
    private AccessibilityNodeInfo findMenuItem() {
        long until = SystemClock.elapsedRealtime() + 15_000;
        int opened = 0;
        while (SystemClock.elapsedRealtime() < until) {
            settle();
            AccessibilityNodeInfo item = menuButton(LABEL);
            if (item != null) return item;
            if (menuButton(CLOSE_OVERFLOW) != null) {
                List<AccessibilityNodeInfo> lists =
                        find(
                                SELF,
                                node ->
                                        !node.isEditable()
                                                && node.getActionList()
                                                        .contains(
                                                                AccessibilityNodeInfo
                                                                        .AccessibilityAction
                                                                        .ACTION_SCROLL_FORWARD));
                require(lists.size() <= 1);
                if (!lists.isEmpty()) {
                    require(menuNode(lists.get(0)));
                    guard();
                    lists.get(0).performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD);
                }
            } else {
                // A late update can close the overflow list again.
                AccessibilityNodeInfo more = menuButton(OPEN_OVERFLOW);
                if (more != null) {
                    require(++opened <= 3);
                    click(more, SELF);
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
                        SELF,
                        n ->
                                label.contentEquals(text(n))
                                        || (n.getContentDescription() != null
                                                && label.contentEquals(
                                                        n.getContentDescription())))) {
            while (node != null && !node.isClickable()) node = node.getParent();
            // The tree can change while it is read. The caller looks again.
            if (node == null) return null;
            require(menuNode(node) && (result == null || result.equals(node)));
            result = node;
        }
        return result;
    }

    private static boolean menuNode(AccessibilityNodeInfo node) {
        CharSequence owner = node.getPackageName();
        return owner != null
                && (SELF.contentEquals(owner) || SYSTEM_UI.contentEquals(owner))
                && !node.isEditable()
                && !node.isPassword();
    }

    private void awaitPreview() {
        await(
                () -> {
                    if (!APP.equals(activePackage())) return false;
                    AccessibilityNodeInfo preview = shareNode("share_text");
                    return preview != null && PREVIEW.contentEquals(text(preview));
                });
        settle();
        require(PREVIEW.contentEquals(text(shareNode("share_text"))));
        require(shareNode("share_shortened") == null && shareNode("share_links") == null);
    }

    private AccessibilityNodeInfo shareNode(String id) {
        List<AccessibilityNodeInfo> nodes =
                find(APP, node -> (APP + ":id/" + id).equals(node.getViewIdResourceName()));
        require(nodes.size() <= 1);
        return nodes.isEmpty() ? null : nodes.get(0);
    }

    /** Clicks only while the expected app is in front. */
    private void click(AccessibilityNodeInfo node, String front) {
        guard();
        require(front.equals(activePackage()));
        require(node.isVisibleToUser() && node.isEnabled() && node.isClickable());
        require(node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private String activePackage() {
        ui.clearCache();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        return root == null || root.getPackageName() == null
                ? null
                : root.getPackageName().toString();
    }

    /** Returns the roots of the app's own windows. No other window's nodes are searched. */
    private List<AccessibilityNodeInfo> windows(String owner) {
        ui.clearCache();
        List<AccessibilityNodeInfo> roots = new ArrayList<>();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null
                    && root.getPackageName() != null
                    && owner.contentEquals(root.getPackageName())) roots.add(root);
        }
        return roots;
    }

    /** Walks the tree, because Android's own searches skip a menu embedded by SystemUI. */
    private List<AccessibilityNodeInfo> find(
            String owner, Predicate<AccessibilityNodeInfo> matches) {
        List<AccessibilityNodeInfo> queue = windows(owner);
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

    private static CharSequence text(AccessibilityNodeInfo node) {
        return node == null || node.getText() == null ? "" : node.getText();
    }

    private void await(BooleanSupplier ready) {
        long until = SystemClock.elapsedRealtime() + 6_000;
        while (true) {
            guard();
            if (ready.getAsBoolean()) return;
            require(SystemClock.elapsedRealtime() < until);
            SystemClock.sleep(100);
        }
    }

    /** Evaluates on the main thread but lets the caller fail, since a throw there would crash. */
    private boolean onMain(BooleanSupplier check) {
        boolean[] pass = new boolean[1];
        runOnMainSync(() -> pass[0] = check.getAsBoolean());
        return pass[0];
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
