package org.jesusos.phoneusetests;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.UiAutomation;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.Region;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.IBinder;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.Display;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Plays the user: consents, confirms, interrupts and reads the screen.
 *
 * <p>During a session, only the shipped Phone Use service enters the text or submits the form.
 */
public final class PhoneUseTests extends Instrumentation {
    private static final String LAB = "org.jesusos.testtarget";
    private static final String PHONE_USE = "org.jesusos.phoneuse";
    private static final String TEXT = "Synthetic Phone Use feedback";
    private static final long WAIT_MS = 10_000;
    private static final String PASSED =
            "access,complete,deny,back,stop,takeover,rotation,half_turn,home,shade,"
                    + "confirm_home,confirm_shade,approved_home,approved_shade,approved_stop,approved_back,"
                    + "notification_stop,draft,lock,confirm_lock,approved_lock";

    private static final String STOPPED = "You stopped Phone Use.";
    private static final String DENIED = "You did not approve";

    /** Names for the host, and how each result starts on the consent screen. */
    private static final String[][] ENDINGS = {
        {"done", "Done."},
        {"user", STOPPED},
        {"denied", DENIED},
        {"left", "Feedback Lab was no longer"},
        {"locked", "The phone was locked."},
        {"stale", "The screen changed"},
        {"changed", "The form did not match"},
        {"draft", "Feedback Lab already had a draft"},
        {"unsupported", "This screen does not allow"},
        {"expired", "The session ran out of time."},
        {"lost", "The connection to Feedback Lab"},
        {"unavailable", "Install Feedback Lab"},
    };

    /** When the user interrupts a session. */
    private enum Moment {
        FORM,
        CONFIRM,
        APPROVED
    }

    /** Longer than the pause before each automated input. */
    private static final long SETTLE_MS = 3_000;

    private UiAutomation ui;
    private KeyguardManager keyguard;
    private String test = "setup";
    private String stage = "setup";
    private String lockDisabled;
    private String stayOn;
    private boolean shadeRequested;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        start();
    }

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        try {
            setUp();
            access();
            complete();
            deny();
            back();
            stopButton();
            takeover();
            rotate("rotation", UiAutomation.ROTATION_FREEZE_90);
            rotate("half_turn", UiAutomation.ROTATION_FREEZE_180);
            leave("home", Moment.FORM, AccessibilityService.GLOBAL_ACTION_HOME);
            leave("shade", Moment.FORM, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
            leave("confirm_home", Moment.CONFIRM, AccessibilityService.GLOBAL_ACTION_HOME);
            confirmShade();
            leave("approved_home", Moment.APPROVED, AccessibilityService.GLOBAL_ACTION_HOME);
            leave(
                    "approved_shade",
                    Moment.APPROVED,
                    AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS);
            approvedStop();
            leave("approved_back", Moment.APPROVED, AccessibilityService.GLOBAL_ACTION_BACK);
            notificationStop();
            draft();
            lock("lock", Moment.FORM);
            lock("confirm_lock", Moment.CONFIRM);
            lock("approved_lock", Moment.APPROVED);
        } catch (Exception | AssertionError e) {
            // No UI text or exception details in the host's result stream.
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            closeShade();
            // Opening the result screen would itself interrupt a pending confirmation.
            result.putString("ended", "confirm_shade".equals(test) ? "unknown" : ended());
            cleanUp();
            finish(Activity.RESULT_CANCELED, result);
            return;
        }
        cleanUp();
        result.putString("result", "PASS");
        result.putString("passed", PASSED);
        finish(Activity.RESULT_OK, result);
    }

    private void setUp() throws Exception {
        keyguard = getContext().getSystemService(KeyguardManager.class);
        require(!keyguard.isKeyguardLocked());
        PackageManager pm = getContext().getPackageManager();
        for (String app : new String[] {LAB, PHONE_USE}) {
            require(
                    pm.checkSignatures(getContext().getPackageName(), app)
                            == PackageManager.SIGNATURE_MATCH);
            require((pm.getApplicationInfo(app, 0).flags & ApplicationInfo.FLAG_TEST_ONLY) != 0);
        }
        ui = getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES);
        AccessibilityServiceInfo info = ui.getServiceInfo();
        info.flags |=
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
                        | AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS;
        ui.setServiceInfo(info);
        // Stands in for the user's answer to the system permission prompt.
        ui.grantRuntimePermission(PHONE_USE, "android.permission.POST_NOTIFICATIONS");

        // Emulators can start without a lock screen, and scripted input does not keep the screen
        // on. Restored afterwards.
        stage = "setup_lock";
        require(!keyguard.isDeviceSecure());
        String disabled = shell("locksettings get-disabled").trim();
        require(disabled.equals("true") || disabled.equals("false"));
        lockDisabled = disabled;
        shell("locksettings set-disabled false");
        require(shell("locksettings get-disabled").trim().equals("false"));
        stage = "setup_awake";
        String awake = shell("settings get global stay_on_while_plugged_in").trim();
        require(awake.matches("null|[0-9]+"));
        stayOn = awake;
        shell("settings put global stay_on_while_plugged_in 15");
    }

    private void cleanUp() {
        if (ui == null) return;
        closeShade();
        try {
            ui.setRotation(UiAutomation.ROTATION_UNFREEZE);
            if (lockDisabled != null) shell("locksettings set-disabled " + lockDisabled);
            if (stayOn != null) {
                shell(
                        "settings "
                                + (stayOn.equals("null") ? "delete" : "put")
                                + " global stay_on_while_plugged_in"
                                + (stayOn.equals("null") ? "" : " " + stayOn));
            }
        } catch (RuntimeException | AssertionError e) {
            // The emulator is disposable, and the result matters more.
        }
    }

    /** Best effort after a failure. Does nothing unless this test left the shade open. */
    private void closeShade() {
        if (!shadeRequested) return;
        try {
            SystemClock.sleep(1_000);
            ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE);
            waitUntil(() -> currentFocus().contains(" u0 ") && !shadeFocused());
            shadeRequested = false;
        } catch (RuntimeException | AssertionError e) {
            // The test has already failed, and that result matters more.
        }
    }

    /** Another app cannot reach the bridge, even with the right signature. */
    private void access() {
        stage = "access";
        ServiceConnection connection =
                new ServiceConnection() {
                    @Override
                    public void onServiceConnected(ComponentName name, IBinder service) {}

                    @Override
                    public void onServiceDisconnected(ComponentName name) {}
                };
        boolean bound;
        try {
            bound =
                    getContext()
                            .bindService(
                                    new Intent().setClassName(LAB, LAB + ".PhoneUseBridge"),
                                    connection,
                                    Context.BIND_AUTO_CREATE);
        } catch (SecurityException expected) {
            bound = false;
        }
        getContext().unbindService(connection);
        require(!bound);
    }

    private void complete() {
        test("complete");
        startSession("");
        step("notification");
        waitUntil(this::hasStopNotification);
        confirm();
        step("approve");
        click(PHONE_USE, "confirm_approve");
        step("submit");
        await(LAB, "status", "Simulated submission 1.");
        require(text(LAB, "feedback").isEmpty());
        expectEnded();
        step("released");
        waitUntil(() -> !hasStopNotification());
        expectResult("Done.");
    }

    private void deny() {
        test("deny");
        startSession("");
        confirm();
        step("answer");
        click(PHONE_USE, "confirm_deny");
        expectNoMoreInput(TEXT);
        expectResult(DENIED);
    }

    private void back() {
        test("back");
        startSession("");
        confirm();
        step("answer");
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
        expectNoMoreInput(TEXT);
        expectResult(DENIED);
    }

    private void stopButton() {
        test("stop");
        startSession("");
        step("press");
        click(LAB, "phone_use_stop");
        expectNoMoreInput("");
        expectResult(STOPPED);
    }

    /** Stop still works between the approval and the submission. */
    private void approvedStop() {
        test("approved_stop");
        startSession("");
        approve();
        step("press");
        click(LAB, "phone_use_stop");
        expectNoMoreInput(TEXT);
        expectResult(STOPPED);
    }

    /** Use the action actually posted by the signed fixture, without clicking inside the shade. */
    private void notificationStop() throws Exception {
        test("notification_stop");
        step("clear");
        waitUntil(() -> !hasStopNotification());
        AccessibilityEvent posted =
                ui.executeAndWaitForEvent(
                        () -> {
                            startSession("");
                            step("posted");
                        },
                        event ->
                                event.getEventType()
                                                == AccessibilityEvent
                                                        .TYPE_NOTIFICATION_STATE_CHANGED
                                        && PHONE_USE.equals(String.valueOf(event.getPackageName()))
                                        && event.getParcelableData() instanceof Notification,
                        WAIT_MS);
        step("action");
        Notification notification = (Notification) posted.getParcelableData();
        require("session".equals(notification.getChannelId()));
        require((notification.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0);
        require(
                "Phone Use is active"
                        .contentEquals(
                                notification.extras.getCharSequence(Notification.EXTRA_TITLE)));
        require(notification.actions != null && notification.actions.length == 1);
        Notification.Action action = notification.actions[0];
        require("Stop".contentEquals(action.title));
        PendingIntent stop = action.actionIntent;
        require(stop != null && stop.isService() && stop.isImmutable());
        require(PHONE_USE.equals(stop.getCreatorPackage()));
        require(
                stop.getCreatorUid()
                        == getContext().getPackageManager().getPackageUid(PHONE_USE, 0));
        require(stop.equals(notification.deleteIntent));

        confirm();
        step("send");
        require(hasStopNotification());
        stop.send();
        step("released");
        waitUntil(() -> !hasStopNotification());
        expectNoMoreInput(TEXT);
        expectResult(STOPPED);
    }

    /** A real touch event outside the Stop button. */
    private void takeover() {
        test("takeover");
        startSession("");
        step("layout");
        AccessibilityNodeInfo status = settledControl(LAB, "status", 200);
        step("target");
        require(!status.isClickable() && !status.isLongClickable() && !status.isEditable());
        Rect area = new Rect();
        status.getBoundsInScreen(area);
        int x = area.centerX();
        int y = area.centerY();
        // Check the live form and the exact point again just before the only gesture.
        AccessibilityNodeInfo root = focusedRoot(LAB);
        require(root != null && root.getWindowId() == status.getWindowId());
        AccessibilityNodeInfo stop = findIn(root, LAB, "phone_use_stop");
        require(stop != null && stop.isVisibleToUser() && stop.isEnabled());
        AccessibilityNodeInfo draft = findIn(root, LAB, "feedback");
        require(draft != null && value(draft).isEmpty());
        Rect current = new Rect();
        AccessibilityNodeInfo target = findIn(root, LAB, "status");
        require(target != null && target.isVisibleToUser());
        target.getBoundsInScreen(current);
        require(current.equals(area));
        step("point");
        require(touchesForm(root.getWindowId(), x, y));
        long now = SystemClock.uptimeMillis();
        for (int action : new int[] {MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            step(action == MotionEvent.ACTION_DOWN ? "down" : "up");
            MotionEvent event =
                    MotionEvent.obtain(now, SystemClock.uptimeMillis(), action, x, y, 0);
            try {
                event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                require(ui.injectInputEvent(event, true));
            } finally {
                event.recycle();
            }
        }
        step("stopped");
        waitUntil(() -> !hasStopNotification());
        expectNoMoreInput("");
        expectResult(STOPPED);
    }

    /** Windows are ordered front to back. Reject points covered by another touchable window. */
    private boolean touchesForm(int windowId, int x, int y) {
        ui.clearCache();
        Region region = new Region();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            window.getRegionInScreen(region);
            if (region.contains(x, y)) {
                return window.getId() == windowId
                        && window.isFocused()
                        && window.isActive()
                        && belongsTo(LAB, window.getRoot());
            }
        }
        return false;
    }

    private void rotate(String name, int rotation) {
        test(name);
        turn(UiAutomation.ROTATION_FREEZE_0);
        startSession("");
        step("turn");
        turn(rotation);
        expectNoMoreInput("");
        step("return");
        turn(UiAutomation.ROTATION_FREEZE_0);
        expectResult("The screen changed before the next action.");
        require(ui.setRotation(UiAutomation.ROTATION_UNFREEZE));
    }

    /** The freeze constants match the display's own rotation constants. */
    private void turn(int rotation) {
        Display display =
                getContext()
                        .getSystemService(DisplayManager.class)
                        .getDisplay(Display.DEFAULT_DISPLAY);
        require(ui.setRotation(rotation));
        waitUntil(() -> display.getRotation() == rotation);
    }

    private void leave(String name, Moment moment, int action) {
        test(name);
        startSession("");
        String draft = reachAndReadDraft(moment);
        step("leave");
        shadeRequested = action == AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS;
        require(ui.performGlobalAction(action));
        if (shadeRequested) waitUntil(this::shadeFocused);
        step("stopped");
        waitUntil(() -> !hasStopNotification());
        SystemClock.sleep(SETTLE_MS);
        if (shadeRequested) {
            require(shadeFocused());
            require(
                    ui.performGlobalAction(
                            AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE));
            waitUntil(() -> currentFocus().contains(" u0 " + LAB + "/"));
            shadeRequested = false;
        }
        step("return");
        // Feedback Lab consumes the cancelling Back press and must keep the same form visible.
        if (action != AccessibilityService.GLOBAL_ACTION_BACK) openLab(false);
        expectNoMoreInput(draft);
        expectResult(
                action == AccessibilityService.GLOBAL_ACTION_BACK
                        ? STOPPED
                        : "Feedback Lab was no longer in front.");
    }

    /** The shade covers an unanswered confirmation without answering, replacing or ending it. */
    private void confirmShade() {
        test("confirm_shade");
        startSession("");
        confirm();
        step("covering");
        settledControl(PHONE_USE, "confirm_deny", 250);
        // Includes the window's identity, so a replacement confirmation would not match.
        String suffix = " u0 " + PHONE_USE + "/" + PHONE_USE + ".ConfirmActivity}";
        waitUntil(() -> currentFocus().endsWith(suffix));
        String confirmation = currentFocus();
        require(confirmation.endsWith(suffix));
        step("open");
        shadeRequested = true;
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS));
        waitUntil(this::shadeFocused);
        SystemClock.sleep(SETTLE_MS);
        step("covered");
        require(shadeFocused());
        require(hasStopNotification());
        require(shadeFocused());
        step("dismiss");
        require(
                ui.performGlobalAction(
                        AccessibilityService.GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE));
        waitUntil(() -> currentFocus().equals(confirmation));
        shadeRequested = false;
        step("disarmed");
        waitUntil(
                () -> {
                    AccessibilityNodeInfo root = focusedRoot(PHONE_USE);
                    if (root == null) return false;
                    AccessibilityNodeInfo button = findIn(root, PHONE_USE, "confirm_approve");
                    if (button == null) return false;
                    require(!button.isEnabled());
                    return true;
                });
        step("rearmed");
        require(await(PHONE_USE, "confirm_text", null).getText().toString().equals(TEXT));
        await(PHONE_USE, "confirm_approve", null);
        step("answer");
        settledControl(PHONE_USE, "confirm_deny", 250);
        require(currentFocus().equals(confirmation));
        click(PHONE_USE, "confirm_deny");
        step("stopped");
        waitUntil(() -> !hasStopNotification());
        expectNoMoreInput(TEXT);
        expectResult(DENIED);
    }

    private boolean shadeFocused() {
        return currentFocus().endsWith(" u0 NotificationShade}");
    }

    /** The focused window as the system names it, or nothing while locked. Never reported. */
    private String currentFocus() {
        if (keyguard.isKeyguardLocked()) return "";
        for (String line : shell("dumpsys window displays").split("\n")) {
            String focus = line.trim();
            if (focus.startsWith("mCurrentFocus=")) return focus;
        }
        return "";
    }

    private void draft() {
        test("draft");
        startSession("My own draft");
        expectNoMoreInput("My own draft");
        expectResult("already had a draft");
    }

    /** Last, because these turn the screen off. Needs the swipe lock that setUp turns on. */
    private void lock(String name, Moment moment) {
        test(name);
        startSession("");
        String draft = reachAndReadDraft(moment);
        step("sleep");
        PowerManager power = getContext().getSystemService(PowerManager.class);
        if (!ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)) {
            shell("input keyevent KEYCODE_SLEEP");
        }
        waitUntil(() -> !power.isInteractive());
        step("keyguard");
        waitUntil(keyguard::isKeyguardLocked);
        // The service has to stop by itself, not because the phone wakes up.
        step("stopped");
        waitUntil(() -> !hasStopNotification());
        SystemClock.sleep(SETTLE_MS);
        require(!power.isInteractive() && keyguard.isKeyguardLocked());
        step("wake");
        shell("input keyevent KEYCODE_WAKEUP");
        waitUntil(power::isInteractive);
        step("unlock");
        shell("wm dismiss-keyguard");
        waitUntil(() -> !keyguard.isKeyguardLocked());
        step("return");
        openLab(false);
        expectNoMoreInput(draft);
        expectResult("The phone was locked.");
    }

    /** Capture before interrupting. A late fill must never become the expected draft. */
    private String reachAndReadDraft(Moment moment) {
        if (moment == Moment.CONFIRM) {
            confirm(); // The confirmation shows the exact text and covers the form.
            return TEXT;
        }
        if (moment == Moment.APPROVED) approve();
        step("draft");
        String draft = text(LAB, "feedback");
        require(draft.equals(moment == Moment.APPROVED ? TEXT : ""));
        return draft;
    }

    /** Approves and returns once the form is back, during the pause before the submission. */
    private void approve() {
        confirm();
        step("approve");
        click(PHONE_USE, "confirm_approve");
        step("approved");
        // Back must reach the form, not a confirmation window still closing over it.
        settledControl(LAB, "phone_use_stop", 250);
    }

    /** Opens a fresh form, gives consent and returns once the Stop bar is visible. */
    private void startSession(String existingDraft) {
        step("form");
        openLab(true);
        await(LAB, "submit", null);
        if (!existingDraft.isEmpty()) enter(LAB, "feedback", existingDraft);
        step("consent");
        openPhoneUse();
        step("text");
        enter(PHONE_USE, "text", TEXT);
        step("focus");
        // A node can be visible while the preceding task still owns a transition.
        // Only act after the same consent window has continuously held focus.
        settledControl(PHONE_USE, "start", 500);
        step("allow");
        click(PHONE_USE, "start");
        step("bar");
        // An existing draft ends the session before the bar can be read reliably.
        if (existingDraft.isEmpty()) {
            settledControl(LAB, "phone_use_stop", 250);
        } else {
            await(LAB, "submit", null);
        }
    }

    /** A window may already have focus while its content is still moving into place. */
    private AccessibilityNodeInfo settledControl(String app, String id, long durationMs) {
        long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
        int previous = -1;
        Rect bounds = new Rect();
        Rect lastBounds = new Rect();
        long since = 0;
        while (SystemClock.elapsedRealtime() < deadline) {
            AccessibilityNodeInfo root = focusedRoot(app);
            AccessibilityNodeInfo node = root == null ? null : findIn(root, app, id);
            if (node != null && node.isVisibleToUser() && node.isEnabled()) {
                node.getBoundsInScreen(bounds);
                long now = SystemClock.elapsedRealtime();
                if (node.getWindowId() != previous || !bounds.equals(lastBounds)) {
                    previous = node.getWindowId();
                    lastBounds.set(bounds);
                    since = now;
                } else if (!bounds.isEmpty() && now - since >= durationMs) {
                    return node;
                }
            } else {
                previous = -1;
            }
            SystemClock.sleep(80);
        }
        throw new AssertionError();
    }

    private AccessibilityNodeInfo focusedRoot(String app) {
        ui.clearCache();
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.isActive() && window.isFocused()) {
                AccessibilityNodeInfo root = window.getRoot();
                if (belongsTo(app, root)) return root;
            }
        }
        return null;
    }

    private void confirm() {
        step("confirm");
        require(await(PHONE_USE, "confirm_text", null).getText().toString().equals(TEXT));
        await(PHONE_USE, "confirm_approve", null);
    }

    private void expectEnded() {
        waitUntil(
                () -> {
                    // Losing focus between two separate window lookups can hide a still-active bar.
                    AccessibilityNodeInfo root = focusedRoot(LAB);
                    return root != null
                            && findIn(root, LAB, "submit") != null
                            && findIn(root, LAB, "phone_use_stop") == null;
                });
    }

    /** The session is over, and the form keeps its draft and records no submission. */
    private void expectNoMoreInput(String expectedDraft) {
        step("ended");
        expectEnded();
        step("draft_return");
        require(text(LAB, "feedback").equals(expectedDraft));
        step("late_confirmation");
        long deadline = SystemClock.elapsedRealtime() + SETTLE_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            require(find(PHONE_USE, "confirm_text") == null);
            SystemClock.sleep(100);
        }
        step("draft_late");
        require(text(LAB, "feedback").equals(expectedDraft));
        step("submission");
        require(!text(LAB, "status").contains("Simulated submission"));
    }

    private void expectResult(String expected) {
        step("result");
        openPhoneUse();
        await(PHONE_USE, "result", expected);
        if (!expected.equals("Done.")) {
            require(text(PHONE_USE, "result").endsWith(" Nothing was submitted."));
        }
    }

    /**
     * Why the last session ended, as a fixed word for the host. Best effort after a failure, and
     * only meaningful for the failed test once its session has started.
     */
    private String ended() {
        if (ui == null) return "unknown";
        try {
            openPhoneUse();
            String result = text(PHONE_USE, "result");
            for (String[] known : ENDINGS) {
                if (result.startsWith(known[1])) return known[0];
            }
            return result.isEmpty() ? "none" : "unknown";
        } catch (RuntimeException | AssertionError e) {
            return "unknown";
        }
    }

    private void test(String name) {
        test = name;
        stage = name;
    }

    private void step(String name) {
        stage = test + "_" + name;
    }

    private void openLab(boolean fresh) {
        open(LAB, ".MainActivity", fresh ? Intent.FLAG_ACTIVITY_CLEAR_TASK : 0);
    }

    private void openPhoneUse() {
        open(PHONE_USE, ".ConsentActivity", 0);
        await(PHONE_USE, "start", null);
    }

    private void open(String app, String activity, int flags) {
        getContext()
                .startActivity(
                        new Intent(Intent.ACTION_MAIN)
                                .addCategory(Intent.CATEGORY_LAUNCHER)
                                .setClassName(app, app + activity)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | flags));
    }

    private boolean hasStopNotification() {
        return shell("cmd notification list").contains("|" + PHONE_USE + "|");
    }

    private String shell(String command) {
        try (InputStream output =
                new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))) {
            return new String(output.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private void click(String app, String id) {
        AccessibilityNodeInfo node = await(app, id, null);
        require(node.isClickable());
        require(node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
    }

    private void enter(String app, String id, String text) {
        Bundle value = new Bundle();
        value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        require(await(app, id, null).performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value));
        await(app, id, text);
    }

    private String text(String app, String id) {
        return value(await(app, id, null));
    }

    private static String value(AccessibilityNodeInfo node) {
        return node.isShowingHintText() || node.getText() == null ? "" : node.getText().toString();
    }

    /** Waits for an enabled control in the active window that contains the expected text. */
    private AccessibilityNodeInfo await(String app, String id, String expected) {
        AccessibilityNodeInfo[] found = new AccessibilityNodeInfo[1];
        waitUntil(
                () -> {
                    AccessibilityNodeInfo node = find(app, id);
                    if (node == null) return false;
                    if (!node.isVisibleToUser()) {
                        node.performAction(
                                AccessibilityNodeInfo.AccessibilityAction.ACTION_SHOW_ON_SCREEN
                                        .getId());
                        return false;
                    }
                    found[0] = node;
                    return node.isEnabled() && (expected == null || value(node).contains(expected));
                });
        return found[0];
    }

    private AccessibilityNodeInfo find(String app, String id) {
        ui.clearCache();
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        if (!belongsTo(app, root)) {
            // The active window can lag behind a relaunched activity or an unlocked screen.
            root = null;
            for (AccessibilityWindowInfo window : ui.getWindows()) {
                if (window.isFocused()) root = window.getRoot();
            }
            if (!belongsTo(app, root)) return null;
        }
        return findIn(root, app, id);
    }

    private static AccessibilityNodeInfo findIn(AccessibilityNodeInfo root, String app, String id) {
        List<AccessibilityNodeInfo> nodes =
                root.findAccessibilityNodeInfosByViewId(app + ":id/" + id);
        return nodes.isEmpty() ? null : nodes.get(0);
    }

    private static boolean belongsTo(String app, AccessibilityNodeInfo root) {
        return root != null
                && root.getPackageName() != null
                && app.contentEquals(root.getPackageName());
    }

    private static void waitUntil(BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + WAIT_MS;
        while (!condition.getAsBoolean()) {
            require(SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(50);
        }
    }

    private static void require(boolean condition) {
        if (!condition) throw new AssertionError();
    }
}
