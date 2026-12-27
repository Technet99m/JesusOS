package org.jesusos.paneltests;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Point;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.style.UnderlineSpan;
import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * UI-only acceptance checks on a fresh, unlocked, English Android emulator, across a real reboot.
 */
public final class PanelTests extends Instrumentation {
    private static final String APP = "org.jesusos.assistant";
    private static final String FIRST = "First synthetic draft includes /time";
    private static final String SECOND = "Second unsent draft";
    private static final String SHARED =
            "/time\n https://example.test/comments/7?token=synthetic#part";
    private static final String DRAFT =
            "Shared text:\n> /time\n\nSource: https://example.test/comments/7";
    private static final String EARLIER = "/time\nhttps://example.test/comments/3?test=removed";
    private static final String EARLIER_QUOTE = "Shared text:\n> /time";
    private static final String EARLIER_WITH_SOURCE =
            EARLIER_QUOTE + "\n\nSource: https://example.test/comments/3";
    private static final String INCLUDE_SOURCE = "share_include_source";
    private static final String SOURCE_LABEL = "Include source link";
    private static final String FOLLOW_UP = "Summarize this comment in one sentence.";
    private static final String SELECTED = "Selected comment\n/time";
    private static final String SELECTED_DRAFT = "Shared text:\n> Selected comment\n> /time";
    private static final String OFFLINE =
            "Saved on this phone. No model is connected. This request hasn’t run.";
    private static final String STOPPED = "Stopped. Your draft is saved on this phone.";

    /** Shorter than the panel's 30 second approval limit, so expiry can't pass as a stop. */
    private static final long EXPIRY_MARGIN_MS = 25_000;

    private static final long SETTLE_MS = 1_000;
    /** Longest that an absence check waits for its missing root or anchor to be reported. */
    private static final long ANCHOR_WAIT_MS = 2_000;

    private UiAutomation ui;
    private KeyguardManager keyguard;
    private String phase;
    private String stage = "setup";
    private long deadline;
    /** The window in which await() or shows() last matched a node. */
    private int matchedWindow = -1;

    private int autoRotate;
    private int userRotation;
    private boolean turned;
    private boolean screenChanged;
    private boolean shadeRequested;
    private boolean restoreDisabledLock;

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
            // The host allows two minutes, which leaves time to restore the screen.
            deadline =
                    SystemClock.elapsedRealtime() + ("interrupt".equals(phase) ? 100_000 : 60_000);
            require(
                    "before".equals(phase)
                            || "after".equals(phase)
                            || "share".equals(phase)
                            || "selection".equals(phase)
                            || "interrupt".equals(phase));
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
            if (!"after".equals(phase)) {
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
            openPanel();

            if ("before".equals(phase)) {
                String history = before();
                stage = "save_marker";
                require(marker.edit().putInt("boot", boot).putString("history", history).commit());
                result.putString(
                        "passed",
                        "offline,stop,retry,threads,cancel,approve,pending,quoted,source");
            } else if ("share".equals(phase)) {
                share();
                result.putString(
                        "passed", "resolve,reject,discard,leave,confirm,isolated,readonly");
            } else if ("selection".equals(phase)) {
                selection();
                result.putString(
                        "passed",
                        "resolve,reject,discard,leave,confirm,result,isolated,instruction");
            } else if ("interrupt".equals(phase)) {
                interrupt();
                stage = "restore";
                require(restore());
                result.putString(
                        "passed", "offline,shade,home,rotate,lock,share,selection,isolated");
            } else {
                after(marker.getString("history", ""));
                stage = "clear_marker";
                require(marker.edit().clear().commit());
                result.putString("passed", "reboot,drafts,history,no_replay,paired,omitted");
            }
        } catch (RuntimeException | AssertionError | PackageManager.NameNotFoundException failure) {
            if ("interrupt".equals(phase))
                result.putString("restored", Boolean.toString(restore()));
            // Keep UI contents, clock readings and exception details out of the result stream.
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            for (StackTraceElement frame : failure.getStackTrace()) {
                if (!PanelTests.class.getName().equals(frame.getClassName())) continue;
                String method = frame.getMethodName();
                if (method.equals("require")
                        || method.equals("await")
                        || method.equals("waitUntil")) continue;
                result.putInt("line", frame.getLineNumber());
                break;
            }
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
        String history = approveTime();
        enter(SECOND);

        stage = "quoted_share";
        tap("close", null);
        send(EARLIER);
        sourcePreview(EARLIER_WITH_SOURCE, true);
        stage = "source_omit";
        tap(INCLUDE_SOURCE, SOURCE_LABEL);
        sourcePreview(EARLIER_QUOTE, false);
        stage = "source_restore";
        tap(INCLUDE_SOURCE, SOURCE_LABEL);
        sourcePreview(EARLIER_WITH_SOURCE, true);
        stage = "source_confirm";
        tap(INCLUDE_SOURCE, SOURCE_LABEL);
        sourcePreview(EARLIER_QUOTE, false);
        confirmShare(3, EARLIER_QUOTE);
        stage = "quoted_instruction";
        enter(FOLLOW_UP);
        quote(EARLIER_QUOTE);
        absent("approve");
        absent("history");
        tap("send", "Save offline");
        paired();
        stage = "quoted_stop";
        tap("stop", "Stop");
        stopped(FOLLOW_UP);
        quote(EARLIER_QUOTE);
        stage = "quoted_retry";
        tap("send", "Retry");
        paired();

        stage = "first_draft";
        select(1);
        offline();
        stage = "second_draft";
        select(2);
        checkHistory(history);
        stage = "quoted_switch";
        select(3);
        paired();
        stage = "pending";
        tap("new_thread", "New thread");
        blankThread(4);
        tap("time", "/time");
        await("draft", "/time");
        review(4, "Review");
        // Deliberately leave this request unapproved when the host reboots the emulator.
        return history;
    }

    private void after(String history) {
        stage = "restored_selection";
        await("threads", "Thread 4");
        stopped("/time");
        noQuote();
        stage = "restored_first";
        select(1);
        offline();
        stage = "restored_second";
        select(2);
        checkHistory(history);
        stage = "restored_pair";
        select(3);
        paired();
        stage = "edit_restored";
        for (String instruction : new String[] {"What is the main point?", FOLLOW_UP}) {
            enter(instruction);
            tap("send", "Save offline");
            quote(EARLIER_QUOTE);
            offline(instruction);
        }
        stage = "no_replay";
        select(4);
        stopped("/time");
        noQuote();
        tap("close", null);
    }

    /** Continues from the exact state the after phase leaves, and stops at the first mismatch. */
    private void share() {
        stage = "share_state";
        await("threads", "Thread 4");
        stopped("/time");
        String history = existing();
        tap("close", null);

        stage = "share_resolve";
        PackageManager packages = getTargetContext().getPackageManager();
        List<ResolveInfo> targets =
                packages.queryIntentActivities(
                        new Intent(Intent.ACTION_SEND).setType("text/plain").setPackage(APP),
                        PackageManager.ResolveInfoFlags.of(0));
        require(
                targets.size() == 1
                        && (APP + ".ShareActivity").equals(targets.get(0).activityInfo.name));
        for (Intent other :
                new Intent[] {
                    new Intent(Intent.ACTION_SEND).setType("image/png"),
                    new Intent(Intent.ACTION_SEND).setType("text/html"),
                    new Intent(Intent.ACTION_SEND_MULTIPLE).setType("text/plain")
                }) {
            require(
                    packages.queryIntentActivities(
                                    other.setPackage(APP), PackageManager.ResolveInfoFlags.of(0))
                            .isEmpty());
        }

        stage = "share_reject";
        send(null);
        noPreview();
        send("https://example.test/link-only");
        noPreview();

        stage = "share_discard";
        send(SHARED);
        await("share_text", DRAFT);
        tap("share_discard", "Discard");
        unchanged();

        stage = "share_leave";
        send(SHARED);
        await("share_text", DRAFT);
        stage = "share_home";
        home();
        stage = "share_reopen";
        unchanged();

        stage = "share_confirm";
        send(SHARED);
        sourcePreview(DRAFT, true);
        confirmShare(5, DRAFT);

        stage = "share_isolated";
        require(history.equals(existing()));
        select(5);
        sharedDraft(DRAFT);
        tap("close", null);
    }

    /** Continues from the exact state the share phase leaves. */
    private void selection() {
        stage = "selection_state";
        await("threads", "Thread 5");
        sharedDraft(DRAFT);
        String history = existing();
        select(5);
        tap("close", null);

        stage = "selection_resolve";
        PackageManager packages = getTargetContext().getPackageManager();
        List<ResolveInfo> targets =
                packages.queryIntentActivities(
                        new Intent(Intent.ACTION_PROCESS_TEXT)
                                .setType("text/plain")
                                .setPackage(APP),
                        PackageManager.ResolveInfoFlags.of(0));
        require(
                targets.size() == 1
                        && (APP + ".ShareActivity").equals(targets.get(0).activityInfo.name)
                        && targets.get(0).activityInfo.exported
                        && targets.get(0).activityInfo.permission == null
                        && "New local draft".contentEquals(targets.get(0).loadLabel(packages)));
        for (String type : new String[] {"image/png", "text/html", null}) {
            require(
                    packages.queryIntentActivities(
                                    new Intent(Intent.ACTION_PROCESS_TEXT)
                                            .setType(type)
                                            .setPackage(APP),
                                    PackageManager.ResolveInfoFlags.of(0))
                            .isEmpty());
        }

        stage = "selection_reject";
        String process = Intent.ACTION_PROCESS_TEXT;
        for (Intent invalid :
                new Intent[] {
                    offer(process),
                    offer(process).putExtra(Intent.EXTRA_TEXT, SELECTED),
                    offer(process).putExtra(Intent.EXTRA_PROCESS_TEXT, 7),
                    offer(process)
                            .putExtra(Intent.EXTRA_PROCESS_TEXT, "https://example.test/link-only")
                            .putExtra(Intent.EXTRA_TEXT, SELECTED),
                    offer(Intent.ACTION_SEND).putExtra(Intent.EXTRA_PROCESS_TEXT, SELECTED)
                }) {
            // A preview would wait for a tap, so a result here means none was shown.
            request(invalid);
            canceled();
        }
        selectionUnchanged();

        stage = "selection_discard";
        preview();
        tap("share_discard", "Discard");
        canceled();
        selectionUnchanged();

        stage = "selection_leave";
        preview();
        stage = "selection_home";
        home();
        stage = "selection_reopen";
        selectionUnchanged();
        // A stopped caller gets its result when it returns to the front.
        caller();
        canceled();

        stage = "selection_confirm";
        preview();
        tap("share_create", "Create draft");
        await("threads", "Thread 6");
        sharedDraft(SELECTED_DRAFT);
        tap("close", null);

        stage = "selection_result";
        caller();
        canceled();

        stage = "selection_isolated";
        openPanel();
        await("threads", "Thread 6");
        sharedDraft(SELECTED_DRAFT);
        require(history.equals(existing()));
        select(5);
        sharedDraft(DRAFT);
        select(6);
        sharedDraft(SELECTED_DRAFT);

        stage = "selection_instruction";
        enter("/time");
        quote(SELECTED_DRAFT);
        absent("approve");
        absent("history");
        review(6, "Review");
        quote(SELECTED_DRAFT);
        String result = approveTime();
        blankInstruction(SELECTED_DRAFT);
        select(5);
        sharedDraft(DRAFT);
        select(6);
        blankInstruction(SELECTED_DRAFT);
        await("history", result);
        stage = "clock_isolation";
        require(history.equals(existing()));
        select(6);
        blankInstruction(SELECTED_DRAFT);
        await("history", result);
        tap("close", null);
        caller();
        require(SelectionActivity.RESULTS.isEmpty());
    }

    /** Needs an empty panel. Every request and preview is interrupted, never approved. */
    private void interrupt() {
        stage = "fresh";
        blankThread(1);
        onlyThread();
        blankThread(1);
        // This uncredentialed emulator can start with swipe lock disabled.
        stage = "setup_lock";
        require(!keyguard.isDeviceSecure());
        String disabled = shell("locksettings get-disabled").trim();
        require("false".equals(disabled) || "true".equals(disabled));
        if ("true".equals(disabled)) {
            restoreDisabledLock = true;
            shell("locksettings set-disabled false");
            require("false".equals(shell("locksettings get-disabled").trim()));
        }
        stage = "offline_shade";
        enter(FIRST);
        tap("send", "Save offline");
        offline();
        shade(true);
        offline();
        tap("stop", "Stop");
        enter("/time");
        tap("close", null);

        stage = "portrait";
        autoRotate = system(Settings.System.ACCELEROMETER_ROTATION);
        userRotation = system(Settings.System.USER_ROTATION);
        caller();
        turn(UiAutomation.ROTATION_FREEZE_0, false);

        String[] interruptions = {"shade", "home", "rotate", "lock"};
        String button = "Review";
        for (String how : interruptions) {
            interruptRequest(how, button);
            button = "Retry";
        }
        stage = "pending_isolated";
        original();
        for (String how : interruptions) interruptShare(how);
        for (String how : interruptions) interruptSelection(how);
        stage = "interrupt_isolated";
        original();
        require(SelectionActivity.RESULTS.isEmpty());
    }

    private void interruptRequest(String how, String button) {
        stage = "pending_" + how;
        // The launcher can hold the display upright, so keep a full-screen activity behind.
        caller();
        stage = "pending_" + how + "_open";
        openPanel();
        await("draft", "/time");
        stage = "pending_" + how + "_review";
        long asked = SystemClock.elapsedRealtime();
        review(1, button);
        stage = "pending_" + how + "_leave";
        interruptWith(
                how,
                () -> {
                    // The status can be scrolled out of view on the short landscape screen.
                    waitUntil(() -> shows("status", STOPPED) && shows("draft", "/time"));
                    absent("approve");
                    absent("history");
                });
        stage = "pending_" + how + "_stopped";
        // SCREEN_OFF finishes the panel. A new intent could mask a missed cancellation.
        if ("lock".equals(how)) waitUntil(() -> activityGone("AssistActivity"));
        // Neither rotation nor a shade dismissal should require another launch.
        if ("home".equals(how) || "lock".equals(how)) openPanel();
        await("threads", "Thread 1");
        stopped("/time");
        require(SystemClock.elapsedRealtime() - asked < EXPIRY_MARGIN_MS);
        tap("close", null);
    }

    private void interruptShare(String how) {
        stage = "share_" + how;
        caller();
        send(SHARED);
        await("share_text", DRAFT);
        interruptWith(how, this::previewGone);
        stage = "share_" + how + "_unchanged";
        if ("lock".equals(how)) previewGone();
        original();
    }

    private void interruptSelection(String how) {
        stage = "selection_" + how;
        preview();
        interruptWith(
                how,
                () -> {
                    canceled();
                    previewGone();
                });
        stage = "selection_" + how + "_unchanged";
        if ("home".equals(how) || "lock".equals(how)) {
            if ("lock".equals(how)) previewGone();
            // A stopped caller gets its result when it returns to the front.
            caller();
            canceled();
        }
        original();
    }

    /**
     * Check the panel or caller before another rotation or launch could dismiss a stale request.
     */
    private void interruptWith(String how, Runnable checkReturn) {
        String name = stage;
        if ("home".equals(how)) {
            home();
            // Do this before another intent can pause the panel or finish the preview.
            stage = name + "_background";
            waitUntil(() -> backgrounded(name.startsWith("pending_")));
        } else if ("rotate".equals(how)) {
            boolean panel = name.startsWith("pending_");
            turn(UiAutomation.ROTATION_FREEZE_90, panel);
            stage = name + "_landscape";
            checkReturn.run();
            stage = name + "_return";
            turn(UiAutomation.ROTATION_FREEZE_0, panel);
        } else if ("shade".equals(how)) {
            shade(name.startsWith("pending_"));
            checkReturn.run();
        } else {
            require("lock".equals(how));
            lock(name);
        }
    }

    /** Verify that the shade took focus while the panel stayed resumed. */
    private void shade(boolean panel) {
        String name = stage;
        stage = name + "_open";
        shadeRequested = true;
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS));
        waitUntil(this::shadeFocused);
        SystemClock.sleep(SETTLE_MS);
        stage = name + "_covered";
        if (panel) require("RESUMED".equals(panelState(shell("dumpsys activity -a activities"))));
        else waitUntil(() -> activityGone("ShareActivity"));
        require(shadeFocused());
        stage = name + "_return";
        require(
                ui.performGlobalAction(
                        AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE));
        String app = panel ? APP : getTargetContext().getPackageName();
        waitUntil(() -> focused(" u0 " + app + "/"));
        shadeRequested = false;
    }

    private boolean shadeFocused() {
        return focused(" u0 NotificationShade}");
    }

    /** The freeze constants match the display's own rotation constants. */
    private void turn(int rotation, boolean panel) {
        Display display =
                getTargetContext()
                        .getSystemService(DisplayManager.class)
                        .getDisplay(Display.DEFAULT_DISPLAY);
        turned = true;
        require(ui.setRotation(rotation));
        // Rotation alone could change without the display area following it.
        boolean landscape = rotation == UiAutomation.ROTATION_FREEZE_90;
        waitUntil(() -> display.getRotation() == rotation && landscape(display) == landscape);
        SystemClock.sleep(SETTLE_MS);
        if (panel) {
            // A relaunch can preserve the window ID. The panel is centered horizontally in
            // both orientations. Reject the previous layout even if its text already matches.
            Point size = new Point();
            display.getRealSize(size);
            waitUntil(
                    () -> {
                        AccessibilityNodeInfo root = root();
                        if (!ours(root)) return false;
                        Rect bounds = new Rect();
                        root.getBoundsInScreen(bounds);
                        int center = bounds.centerX();
                        return !bounds.isEmpty()
                                && Math.abs(center - size.x / 2) < Math.abs(center - size.y / 2);
                    });
        }
    }

    private static boolean landscape(Display display) {
        Point size = new Point();
        display.getRealSize(size);
        return size.x > size.y;
    }

    private void lock(String name) {
        PowerManager power = getTargetContext().getSystemService(PowerManager.class);
        require(power.isInteractive() && !keyguard.isKeyguardLocked());
        stage = name + "_sleep";
        screenChanged = true;
        if (!ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)) {
            shell("input keyevent KEYCODE_SLEEP");
        }
        waitUntil(() -> !power.isInteractive());
        stage = name + "_keyguard";
        waitUntil(keyguard::isKeyguardLocked);
        SystemClock.sleep(SETTLE_MS);
        require(!power.isInteractive() && keyguard.isKeyguardLocked());
        stage = name + "_unlock";
        unlock();
    }

    /** Only dismisses a lock screen without a credential. */
    private void unlock() {
        PowerManager power = getTargetContext().getSystemService(PowerManager.class);
        require(!keyguard.isDeviceSecure());
        shell("input keyevent KEYCODE_WAKEUP");
        waitUntil(power::isInteractive);
        shell("wm dismiss-keyguard");
        waitUntil(() -> !keyguard.isKeyguardLocked());
        SystemClock.sleep(SETTLE_MS);
        require(power.isInteractive() && !keyguard.isKeyguardLocked());
        screenChanged = false;
    }

    /** Returns the screen and rotation to how the interrupt phase found them. */
    private boolean restore() {
        if (ui == null) return true;
        boolean restored = true;
        deadline = SystemClock.elapsedRealtime() + 15_000;
        if (shadeRequested) {
            try {
                ui.performGlobalAction(
                        AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
                SystemClock.sleep(SETTLE_MS);
                waitUntil(() -> focused(" u0 ") && !shadeFocused());
                shadeRequested = false;
            } catch (RuntimeException | AssertionError failure) {
                restored = false;
            }
        }
        if (turned) {
            try {
                require(ui.setRotation(userRotation));
                if (autoRotate == 1) require(ui.setRotation(UiAutomation.ROTATION_UNFREEZE));
                waitUntil(
                        () ->
                                system(Settings.System.ACCELEROMETER_ROTATION) == autoRotate
                                        && system(Settings.System.USER_ROTATION) == userRotation);
                turned = false;
            } catch (RuntimeException | AssertionError failure) {
                restored = false;
            }
        }
        if (screenChanged) {
            try {
                unlock();
            } catch (RuntimeException | AssertionError failure) {
                restored = false;
            }
        }
        if (restoreDisabledLock) {
            try {
                require(!keyguard.isDeviceSecure());
                shell("locksettings set-disabled true");
                require("true".equals(shell("locksettings get-disabled").trim()));
                restoreDisabledLock = false;
            } catch (RuntimeException | AssertionError failure) {
                restored = false;
            }
        }
        return restored;
    }

    private int system(String name) {
        return Settings.System.getInt(getTargetContext().getContentResolver(), name, 0);
    }

    private String shell(String command) {
        try (InputStream output =
                new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))) {
            int limit = 2 * 1024 * 1024;
            byte[] data = output.readNBytes(limit + 1);
            require(data.length <= limit);
            return new String(data, StandardCharsets.UTF_8);
        } catch (IOException failure) {
            throw new AssertionError(failure);
        }
    }

    private void waitUntil(BooleanSupplier condition) {
        long until = Math.min(deadline, SystemClock.elapsedRealtime() + 8_000);
        while (!condition.getAsBoolean()) {
            require(SystemClock.elapsedRealtime() < until);
            SystemClock.sleep(100);
        }
    }

    /** Matches without requiring the node to be scrolled into view. */
    private boolean shows(String id, String expected) {
        AccessibilityNodeInfo root = root();
        if (!ours(root)) return false;
        for (AccessibilityNodeInfo node :
                root.findAccessibilityNodeInfosByViewId(APP + ":id/" + id)) {
            if (ours(node) && value(node).equals(expected)) {
                matchedWindow = root.getWindowId();
                return true;
            }
        }
        return false;
    }

    private void previewGone() {
        waitUntil(
                () -> {
                    AccessibilityNodeInfo root = root();
                    return root != null
                            && (!ours(root)
                                    || root.findAccessibilityNodeInfosByViewId(
                                                    APP + ":id/share_text")
                                            .isEmpty());
                });
        noPreview();
    }

    /** The stopped request is still the only thread. */
    private void original() {
        openPanel();
        await("threads", "Thread 1");
        stopped("/time");
        onlyThread();
        stopped("/time");
        tap("close", null);
    }

    /** Reads the whole thread menu, then selects the only entry again to close it. */
    private void onlyThread() {
        tap("threads", "Thread 1");
        // The last row exists only in the menu, unlike the label on the button that opens it.
        await(null, "Delete this thread");
        AccessibilityNodeInfo menu = root();
        require(ours(menu));
        AccessibilityNodeInfo only = null;
        for (AccessibilityNodeInfo node : menu.findAccessibilityNodeInfosByText("Thread")) {
            if (!value(node).startsWith("Thread ")) continue;
            require(value(node).equals("Thread 1") && (only == null || only.equals(node)));
            only = node;
        }
        require(only != null);
        selectRow("Thread 1");
        await("threads", "Thread 1");
    }

    /** Only the action's own text extra may count. Everything set here must be ignored. */
    private static Intent offer(String action) {
        Intent intent =
                new Intent(action)
                        .setType("text/plain")
                        .setClassName(APP, APP + ".ShareActivity")
                        .putExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, false)
                        .putExtra(Intent.EXTRA_SUBJECT, "Ignored subject")
                        .putExtra("prompt", "/time");
        intent.setClipData(ClipData.newPlainText("Ignored label", "Ignored clip"));
        return intent;
    }

    private void preview() {
        SpannableString styled = new SpannableString(SELECTED);
        styled.setSpan(new UnderlineSpan(), 0, 8, 0);
        request(
                offer(Intent.ACTION_PROCESS_TEXT)
                        .putExtra(Intent.EXTRA_PROCESS_TEXT, styled)
                        .putExtra(Intent.EXTRA_TEXT, "Ignored text"));
        await("share_text", SELECTED_DRAFT);
        absent(INCLUDE_SOURCE, "share_text");
        require(SelectionActivity.RESULTS.isEmpty());
    }

    private void request(Intent intent) {
        SelectionActivity caller = caller();
        require(SelectionActivity.RESULTS.isEmpty());
        runOnMainSync(() -> caller.startActivityForResult(intent, SelectionActivity.REQUEST));
    }

    /** Starts the calling activity, or returns its existing task to the front. */
    private SelectionActivity caller() {
        SelectionActivity current = SelectionActivity.focused;
        if (current != null) return current;
        getTargetContext()
                .startActivity(
                        new Intent(getTargetContext(), SelectionActivity.class)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        long until = SystemClock.elapsedRealtime() + 6_000;
        while (true) {
            SelectionActivity caller = SelectionActivity.focused;
            if (caller != null) return caller;
            require(
                    SystemClock.elapsedRealtime() < until
                            && SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(100);
        }
    }

    /** Requires one RESULT_CANCELED without data for the last request. */
    private void canceled() {
        long until = SystemClock.elapsedRealtime() + 6_000;
        Boolean empty;
        while ((empty = SelectionActivity.RESULTS.poll()) == null) {
            require(
                    SystemClock.elapsedRealtime() < until
                            && SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(100);
        }
        require(empty && SelectionActivity.RESULTS.isEmpty());
    }

    private void selectionUnchanged() {
        openPanel();
        await("threads", "Thread 5");
        sharedDraft(DRAFT);
        tap("close", null);
    }

    private void home() {
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME));
        // The active accessibility root can lag behind window focus after Home.
        // Require the user-0 launcher in two separate window manager observations.
        waitUntil(this::launcherFocused);
        SystemClock.sleep(250);
        require(launcherFocused());
    }

    private boolean launcherFocused() {
        return focused(" u0 com.android.launcher3/");
    }

    private boolean focused(String name) {
        // UiAutomation passes command arguments directly, without a shell pipeline.
        if (keyguard.isKeyguardLocked()) return false;
        for (String line : shell("dumpsys window displays").split("\n")) {
            if (line.trim().startsWith("mCurrentFocus=")) {
                return line.contains(name);
            }
        }
        return false;
    }

    private boolean activityGone(String simpleName) {
        String dump = shell("dumpsys activity -a activities");
        return dump.contains("mActivityComponent=com.android.launcher3/")
                && !dump.contains("mActivityComponent=" + APP + "/." + simpleName);
    }

    private boolean backgrounded(boolean pending) {
        String dump = shell("dumpsys activity -a activities");
        if (!dump.contains("mActivityComponent=com.android.launcher3/")
                || dump.contains("mActivityComponent=" + APP + "/.ShareActivity")) return false;
        if (!pending) return true;
        String state = panelState(dump);
        return state.equals("PAUSED") || state.equals("STOPPED");
    }

    private static String panelState(String dump) {
        boolean panel = false;
        for (String line : dump.split("\n")) {
            line = line.trim();
            if (line.startsWith("mActivityComponent="))
                panel = line.equals("mActivityComponent=" + APP + "/.AssistActivity");
            if (panel && line.startsWith("state="))
                return line.substring("state=".length()).split(" ", 2)[0];
        }
        return "";
    }

    private void send(String text) {
        Intent intent =
                new Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .setClassName(APP, APP + ".ShareActivity")
                        .putExtra(Intent.EXTRA_SUBJECT, "Ignored subject")
                        .putExtra("prompt", "/time")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (text != null) intent.putExtra(Intent.EXTRA_TEXT, text);
        getTargetContext().startActivity(intent);
    }

    private void noPreview() {
        long until = SystemClock.elapsedRealtime() + 2_000;
        do {
            AccessibilityNodeInfo root = root();
            require(
                    !ours(root)
                            || root.findAccessibilityNodeInfosByViewId(APP + ":id/share_text")
                                    .isEmpty());
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
    }

    private void unchanged() {
        openPanel();
        // A new draft would be selected, so thread 4 also shows that none was created.
        await("threads", "Thread 4");
        stopped("/time");
        noQuote();
        tap("close", null);
    }

    /** Verify all four threads from the reboot phases, ending on the stopped request. */
    private String existing() {
        select(1);
        offline();
        select(2);
        String history = value(await("history", null));
        require(history.startsWith("/time"));
        checkHistory(history);
        select(3);
        paired();
        select(4);
        stopped("/time");
        noQuote();
        return history;
    }

    private void noQuote() {
        absent("quoted_context");
        absent("quote_shortened");
        absent("quote_links");
    }

    private void sourcePreview(String expected, boolean included) {
        await("share_text", expected);
        await("share_links", null);
        AccessibilityNodeInfo box = await(INCLUDE_SOURCE, SOURCE_LABEL);
        require(
                "android.widget.CheckBox".contentEquals(box.getClassName())
                        && box.isCheckable()
                        && box.isEnabled()
                        && box.isClickable()
                        && box.isChecked() == included);
    }

    private void confirmShare(int id, String expected) {
        // A source change briefly disables confirmation. Wait before the single guarded tap.
        waitUntil(() -> await("share_create", "Create draft").isEnabled());
        tap("share_create", "Create draft");
        await("threads", "Thread " + id);
        sharedDraft(expected);
        AccessibilityNodeInfo readOnly = await("quoted_context", expected);
        Bundle change = new Bundle();
        change.putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Replacement");
        require(!readOnly.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, change));
        sharedDraft(expected);
    }

    private void quote(String text) {
        AccessibilityNodeInfo node = await("quoted_context", text);
        require(
                "android.widget.TextView".contentEquals(node.getClassName())
                        && !node.isEditable()
                        && !node.isClickable()
                        && !node.isLongClickable()
                        && !node.getActionList().contains(AccessibilityAction.ACTION_SET_TEXT));
        absent("time");
        absent("quote_shortened");
        if (DRAFT.equals(text) || EARLIER_QUOTE.equals(text))
            await("quote_links", "Links were changed or removed.");
        else absent("quote_links");
    }

    private void blankInstruction(String text) {
        quote(text);
        AccessibilityNodeInfo draft = await("draft", "");
        require(draft.isEditable() && draft.isEnabled());
        require(!await("send", "Save offline").isEnabled());
        absent("approve");
        absent("stop");
    }

    private void sharedDraft(String text) {
        blankInstruction(text);
        absent("history");
    }

    private void paired() {
        quote(EARLIER_QUOTE);
        offline(FOLLOW_UP);
    }

    private void openPanel() {
        getTargetContext()
                .startActivity(
                        new Intent(Intent.ACTION_ASSIST)
                                .setClassName(APP, APP + ".AssistActivity")
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void blankThread(int id) {
        await("threads", "Thread " + id);
        await("draft", "");
        noQuote();
        absent("history");
        absent("approve");
    }

    private void offline() {
        offline(FIRST);
        noQuote();
    }

    private void offline(String draft) {
        await("status", OFFLINE);
        await("draft", draft);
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

    private String approveTime() {
        tap("approve", "Run once");
        await("draft", "");
        String history = value(await("history", null));
        require(
                history.startsWith("/time")
                        && history.contains("·")
                        && !history.contains("\n")
                        && history.lastIndexOf("/time") == 0);
        absent("approve");
        return history;
    }

    private void checkHistory(String history) {
        await("draft", SECOND);
        await("history", history);
        await("send", "Save offline");
        noQuote();
        absent("approve");
    }

    private void select(int id) {
        tap("threads", null);
        // The popup's dynamic framework rows have no application IDs. Match an exact label
        // and only ascend within this app to its clickable list item.
        String label = "Thread " + id;
        selectRow(label);
        await("threads", label);
    }

    /** A popup can expose its text before its list items are visible and enabled. */
    private void selectRow(String label) {
        long until = Math.min(deadline, SystemClock.elapsedRealtime() + 6_000);
        while (SystemClock.elapsedRealtime() < until) {
            AccessibilityNodeInfo menu = root();
            if (ours(menu)
                    && menu.findAccessibilityNodeInfosByViewId(APP + ":id/threads").isEmpty()) {
                for (AccessibilityNodeInfo text : menu.findAccessibilityNodeInfosByText(label)) {
                    if (!ours(text) || !label.equals(value(text)) || !text.isVisibleToUser())
                        continue;
                    AccessibilityNodeInfo row = text;
                    while (ours(row) && !row.isClickable()) row = row.getParent();
                    if (ours(row) && row.isVisibleToUser() && row.isEnabled()) {
                        click(row);
                        return;
                    }
                }
            }
            SystemClock.sleep(100);
        }
        throw new AssertionError();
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
        // Accessibility can see a new panel before Android delivers window focus.
        // Wait for focus and resolve the button again. Never repeat a click.
        await(id, label);
        String target = " u0 " + APP + "/";
        waitUntil(() -> focused(target));
        SystemClock.sleep(100);
        require(focused(target));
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
        absent(id, "draft");
    }

    /**
     * Wait only for a missing root or anchor in the last matched window. Reject an observed
     * forbidden node even if the anchor is temporarily missing during a redraw.
     */
    private void absent(String id, String anchor) {
        long until = Math.min(deadline, SystemClock.elapsedRealtime() + ANCHOR_WAIT_MS);
        require(matchedWindow >= 0);
        boolean sawRoot = false;
        do {
            AccessibilityNodeInfo root = root();
            if (root != null) {
                require(ours(root));
                require(root.getWindowId() == matchedWindow);
                sawRoot = true;
                require(root.findAccessibilityNodeInfosByViewId(APP + ":id/" + id).isEmpty());
                if (!root.findAccessibilityNodeInfosByViewId(APP + ":id/" + anchor).isEmpty()) {
                    // Check again now that the window is reporting its nodes.
                    require(root.findAccessibilityNodeInfosByViewId(APP + ":id/" + id).isEmpty());
                    return;
                }
            }
            SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
        // Keep separate failure lines for a missing window and a missing anchor.
        require(sawRoot);
        throw new AssertionError();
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
                    if (node.isVisibleToUser()) {
                        matchedWindow = root.getWindowId();
                        return node;
                    }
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
