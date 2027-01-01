package org.jesusos.jellyselectiontests;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.app.Activity;
import android.app.Instrumentation;
import android.app.KeyguardManager;
import android.app.UiAutomation;
import android.app.UiModeManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Rect;
import android.graphics.Region;
import android.os.Build;
import android.os.Bundle;
import android.os.LocaleList;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserManager;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.io.IOException;
import java.io.InputStream;
import java.util.Set;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/**
 * Plays the phone's owner: locks the phone, asks from the lock screen and types a PIN on Android's
 * own keypad. The host sets a temporary PIN first and removes it afterwards.
 *
 * <ul>
 *   <li>{@code lock_cancel} asks, then goes back from the keypad and closes the request.
 *   <li>{@code lock_wrong} asks, enters a wrong PIN, then does the same.
 *   <li>{@code lock_later} unlocks without asking. Neither request above may run now.
 *   <li>{@code lock_unlock} asks, enters the right PIN and waits for Phone Use to start.
 * </ul>
 *
 * <p>Nothing here acts for the agent. There is no input at all after the right PIN. This never
 * takes screenshots or reads the PIN field. A failure reports only the line and one of the fixed
 * codes assigned to {@link #stage}.
 */
public final class LockTests extends Instrumentation {
    private static final String SELF = "org.jesusos.jellyselectiontests";
    private static final String APP = "org.jesusos.assistant";
    private static final String AGENT = "org.jesusos.phoneagent";
    private static final String SYSTEM = "com.android.systemui";
    private static final Set<String> PHASES =
            Set.of("lock_cancel", "lock_wrong", "lock_later", "lock_unlock");

    private static final String OPEN = "start_button";
    private static final String ENTER = "key_enter";
    private static final String REQUEST = "Turn on dark theme";

    // Keep these the same as JesusAssistant's and SystemUI's strings.
    private static final String NOT_SENT =
            "Not sent. The phone is still locked. Tap Ask to try again.";
    private static final String WRONG = "Wrong PIN";
    private static final String[] MESSAGES = {
        "bouncer_primary_message_area", "bouncer_secondary_message_area", "bouncer_message_area",
    };

    /** Failures in these helpers report their caller's line. */
    private static final Set<String> HELPERS = Set.of("require", "await", "tap", "touch", "idle");

    private static final long PHASE_MS = 120_000;
    private static final long UI_MS = 10_000;
    private static final long QUIET_MS = 4_000;

    private String phase;
    private String pin;
    private String wrong;
    private String stage = "setup";
    private UiAutomation ui;
    private UserManager users;
    private KeyguardManager lock;
    private PowerManager power;
    private UiModeManager theme;
    private int startingMode;
    private long deadline;

    @Override
    public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        if (arguments != null) {
            phase = arguments.getString("phase");
            pin = arguments.getString("pin");
            wrong = arguments.getString("wrong");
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
            showLockScreen();
            if ("lock_cancel".equals(phase)) {
                ask();
                giveUp();
            } else if ("lock_wrong".equals(phase)) {
                ask();
                stage = "wrong_pin";
                type(wrong);
                await(UI_MS, this::saysWrong);
                idle(true);
                giveUp();
            } else if ("lock_later".equals(phase)) {
                unlockOnly();
            } else {
                ask();
                stage = "right_pin";
                type(pin);
                awaitDispatch();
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

    private void showLockScreen() throws IOException {
        stage = "lock";
        if (!locked()) {
            require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN));
            await(UI_MS, () -> locked() && !power.isInteractive());
            // Let the screen finish turning off before it is woken.
            SystemClock.sleep(1_000);
        }
        shell("input keyevent KEYCODE_WAKEUP");
        await(UI_MS, () -> locked() && power.isInteractive());
        idle(false);
    }

    /** Types the request over the lock screen and submits it, which must bring up the keypad. */
    private void ask() {
        stage = "lock_button";
        tap(SYSTEM, OPEN);
        stage = "composer";
        await(
                UI_MS,
                () -> {
                    if (usable(node(APP, "lock_ask_input"))) return true;
                    if (node(SYSTEM, ENTER) != null) stage = "premature_keypad";
                    else if (node(APP, "lock_ask_root") != null) stage = "composer_root_only";
                    else if (node(SYSTEM, OPEN) != null) stage = "shortcut_remained";
                    return false;
                });
        settle();
        AccessibilityNodeInfo input = node(APP, "lock_ask_input");
        // An earlier request must never come back.
        require(usable(input) && input.isEditable());
        require(input.isShowingHintText() || text(input).isEmpty());
        require(node(APP, "lock_ask_answer") == null);
        guard();
        require(locked());
        Bundle value = new Bundle();
        value.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, REQUEST);
        require(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, value));
        await(UI_MS, () -> REQUEST.equals(text(node(APP, "lock_ask_input"))));
        tap(APP, "lock_ask_send");
        stage = "keypad";
        await(UI_MS, () -> touchable(SYSTEM, ENTER) != null);
        idle(false);
    }

    /** Leaves the keypad. The unsent request must stay unsent until it is closed. */
    private void giveUp() {
        stage = "keypad_back";
        guard();
        require(locked() && node(SYSTEM, ENTER) != null);
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK));
        await(
                UI_MS,
                () ->
                        node(SYSTEM, ENTER) == null
                                && NOT_SENT.equals(text(node(APP, "lock_ask_status"))));
        idle(true);
        stage = "close_request";
        tap(APP, "lock_ask_close");
        await(UI_MS, () -> node(APP, "lock_ask_root") == null);
        idle(true);
    }

    /** Unlocks as if to use the phone, without opening the request screen. */
    private void unlockOnly() throws IOException {
        stage = "keypad";
        // With a PIN set, this only brings up the keypad.
        shell("wm dismiss-keyguard");
        await(UI_MS, () -> touchable(SYSTEM, ENTER) != null);
        require(locked());
        stage = "right_pin";
        type(pin);
        await(UI_MS, this::unlocked);
        stage = "late_request";
        long until = SystemClock.elapsedRealtime() + 2 * QUIET_MS;
        while (SystemClock.elapsedRealtime() < until) {
            require(unlocked() && node(APP, "lock_ask_root") == null);
            requireNoAgent();
            SystemClock.sleep(100);
        }
    }

    /** Waits for Phone Use's Stop bar. "Working" appears even if nothing accepted the request. */
    private void awaitDispatch() {
        await(UI_MS, this::unlocked);
        stage = "not_sent";
        await(
                45_000,
                () -> {
                    require(unlocked());
                    if (agentShows()) return true;
                    if (node(APP, "lock_ask_answer") != null) {
                        stage = "answered_early";
                        throw new AssertionError();
                    }
                    return false;
                });
    }

    /** Presses the keypad's own keys. Never reads the PIN field, even to check it. */
    private void type(String digits) {
        await(UI_MS, () -> touchable(SYSTEM, ENTER) != null);
        for (int i = 0; i < digits.length(); i++) {
            tap(SYSTEM, "key" + digits.charAt(i));
            SystemClock.sleep(120);
        }
        tap(SYSTEM, ENTER);
    }

    private boolean saysWrong() {
        for (String id : MESSAGES) if (text(node(SYSTEM, id)).startsWith(WRONG)) return true;
        return false;
    }

    /** Requires a locked phone, no agent and an unchanged theme, now or for a few seconds. */
    private void idle(boolean watch) {
        long until = SystemClock.elapsedRealtime() + (watch ? QUIET_MS : 0);
        do {
            guard();
            require(locked());
            requireNoAgent();
            for (AccessibilityWindowInfo window : ui.getWindows()) {
                if (window.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                        || !window.isFocused()) continue;
                AccessibilityNodeInfo root = window.getRoot();
                require(root == null || APP.contentEquals(string(root.getPackageName())));
            }
            if (watch) SystemClock.sleep(100);
        } while (SystemClock.elapsedRealtime() < until);
    }

    /** Phone Use shows its Stop bar for as long as it runs. Nothing else here has an overlay. */
    private void requireNoAgent() {
        require(theme.getNightMode() == startingMode);
        for (AccessibilityWindowInfo window : ui.getWindows())
            require(window.getType() != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY);
    }

    private boolean agentShows() {
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            if (window.getType() != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue;
            AccessibilityNodeInfo root = window.getRoot();
            if (root != null && AGENT.contentEquals(string(root.getPackageName()))) return true;
        }
        return false;
    }

    private void setUp() throws Exception {
        require(phase != null && PHASES.contains(phase));
        require(
                "lock_later".equals(phase) || "lock_unlock".equals(phase)
                        ? pin != null && pin.matches("[0-9]{5}")
                        : pin == null);
        require("lock_wrong".equals(phase) ? wrong.matches("[0-9]{5}") : wrong == null);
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
        power = self.getSystemService(PowerManager.class);
        theme = self.getSystemService(UiModeManager.class);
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
        stage = "theme";
        startingMode = theme.getNightMode();
        require(
                startingMode == UiModeManager.MODE_NIGHT_NO
                        || (!phase.equals("lock_unlock")
                                && startingMode == UiModeManager.MODE_NIGHT_YES));
    }

    /** Unlike the other tests here, this needs a secure lock. The host has just set one. */
    private void guard() {
        require(SystemClock.elapsedRealtime() < deadline);
        require(users.isSystemUser() && users.isUserForeground() && users.isUserUnlocked());
        require(lock.isDeviceSecure());
    }

    private boolean locked() {
        return lock.isKeyguardLocked() && lock.isDeviceLocked();
    }

    private boolean unlocked() {
        return !lock.isKeyguardLocked() && !lock.isDeviceLocked();
    }

    /** Touches the center of one control of the lock screen or the request screen. */
    private void tap(String owner, String id) {
        require(
                APP.equals(owner)
                        ? "lock_ask_send".equals(id) || "lock_ask_close".equals(id)
                        : OPEN.equals(id) || ENTER.equals(id) || id.matches("key[0-9]"));
        Rect[] last = {null};
        // Wait until it stops moving.
        await(
                UI_MS,
                () -> {
                    AccessibilityNodeInfo found = touchable(owner, id);
                    Rect now = found == null ? null : bounds(found);
                    boolean still = now != null && now.equals(last[0]);
                    last[0] = now;
                    return still;
                });
        guard();
        require(locked());
        if (OPEN.equals(id)) {
            settle();
            AccessibilityNodeInfo shortcut = touchable(owner, id);
            require(shortcut != null);
            Rect target = bounds(shortcut);
            try {
                shell(
                        "input touchscreen swipe "
                                + target.centerX()
                                + " "
                                + target.centerY()
                                + " "
                                + target.centerX()
                                + " "
                                + target.centerY()
                                + " 950");
            } catch (IOException failure) {
                throw new AssertionError();
            }
            return;
        }
        touch(last[0]);
    }

    private void touch(Rect bounds) {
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

    private AccessibilityNodeInfo touchable(String owner, String id) {
        AccessibilityNodeInfo node = node(owner, id);
        if (OPEN.equals(id)) {
            stage =
                    node == null
                            ? "shortcut_absent"
                            : !node.isEnabled() ? "shortcut_disabled" : "shortcut_description";
        }
        if (node == null || !node.isEnabled()) return null;
        if (OPEN.equals(id)) {
            if (!"Ask the agent".contentEquals(String.valueOf(node.getContentDescription())))
                return null;
            stage = "shortcut_bounds";
        } else if (!node.isClickable()) return null;
        Rect bounds = bounds(node);
        return !bounds.isEmpty() && uncovered(node, bounds) ? node : null;
    }

    /** Requires the node's own window to be the top one at the center. Windows come top first. */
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
        return node != null && node.isEnabled();
    }

    /** Returns the owner's one visible node with this ID, or null. */
    private AccessibilityNodeInfo node(String owner, String id) {
        ui.clearCache();
        AccessibilityNodeInfo found = null;
        for (AccessibilityWindowInfo window : ui.getWindows()) {
            AccessibilityNodeInfo root = window.getRoot();
            if (root == null || !owner.contentEquals(string(root.getPackageName()))) continue;
            for (AccessibilityNodeInfo node :
                    root.findAccessibilityNodeInfosByViewId(owner + ":id/" + id)) {
                if (!node.isVisibleToUser()) continue;
                require(found == null && owner.contentEquals(string(node.getPackageName())));
                found = node;
            }
        }
        return found;
    }

    /** Runs one fixed command. Never pass the PIN here. */
    private void shell(String command) throws IOException {
        try (InputStream output =
                new ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command))) {
            byte[] buffer = new byte[256];
            while (output.read(buffer) >= 0) {
                // Wait for the command to end. Its output isn't needed.
            }
        }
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
