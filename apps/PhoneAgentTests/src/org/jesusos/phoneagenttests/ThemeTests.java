package org.jesusos.phoneagenttests;

import android.accessibilityservice.AccessibilityService;
import android.app.Activity;
import android.app.UiModeManager;
import android.content.res.Configuration;
import android.graphics.Rect;
import android.net.Uri;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;
import java.util.UUID;

/**
 * Asks the agent to switch the dark theme, interrupts it, or reads the theme from Android.
 *
 * <p>Never opens Settings or changes the theme. Its only input is the request, a press on Stop and
 * one touch where Settings has nothing to activate.
 */
public final class ThemeTests extends PhoneAgentTests {
    private static final String SETTINGS = "com.android.settings";

    /** How long the agent has to reach a Settings screen that can be touched safely. */
    private static final long SETTINGS_MS = 30_000;

    @Override
    public void onStart() {
        Bundle result = new Bundle();
        int code = Activity.RESULT_CANCELED;
        try {
            String phase = arguments.getString("phase", "");
            switch (phase) {
                case "theme_denied":
                    denied();
                    break;
                case "theme_lock":
                    lock();
                    break;
                case "theme_start":
                    request("Turn on dark theme");
                    break;
                case "theme_restore":
                    request("Turn off dark theme");
                    break;
                case "theme_off":
                    verify(false);
                    break;
                case "theme_on":
                    verify(true);
                    break;
                case "theme_stop":
                    stop();
                    break;
                case "theme_takeover":
                    takeOver();
                    break;
                default:
                    throw new AssertionError();
            }
            result.putString("result", "PASS");
            result.putString("passed", phase);
            code = Activity.RESULT_OK;
        } catch (Exception | AssertionError failure) {
            // Never return screen text or exception messages.
            result.putString("result", "FAIL");
            result.putString("failed", stage);
            result.putInt("line", line(failure));
        }
        finish(code, result);
    }

    private void denied() {
        requireLight();
        stage = "caller";
        Bundle extras = new Bundle();
        extras.putString("task", "Turn on dark theme");
        try {
            getTargetContext()
                    .getContentResolver()
                    .call(
                            Uri.parse("content://org.jesusos.phoneagent.tasks"),
                            "start",
                            UUID.randomUUID().toString(),
                            extras);
            throw new AssertionError();
        } catch (SecurityException denied) {
            require(control("Stop") == null);
            verify(false);
        }
    }

    private void lock() {
        stage = "lock";
        connect();
        boolean dark = isTheme(true);
        require(isTheme(dark));
        await(WAIT_MS, () -> control("Stop") != null);
        require(ui.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN));
        PowerManager power = getTargetContext().getSystemService(PowerManager.class);
        await(END_MS, () -> !power.isInteractive());
        awaitEnd(END_MS);
        verify(dark);
        require(!power.isInteractive());
    }

    private void request(String task) {
        stage = "setup";
        connect();
        submit(task);
    }

    /** Works without accessibility, because the switch can rebuild every window. */
    private void verify(boolean dark) {
        stage = "theme";
        await(WAIT_MS, () -> isTheme(dark));
        stage = "unstable";
        long deadline = SystemClock.elapsedRealtime() + STABLE_MS;
        do {
            SystemClock.sleep(100);
            require(isTheme(dark));
        } while (SystemClock.elapsedRealtime() < deadline);
    }

    /** Both the user's choice and the configuration apps receive must agree. */
    private boolean isTheme(boolean dark) {
        int chosen = getTargetContext().getSystemService(UiModeManager.class).getNightMode();
        int applied =
                getTargetContext().getResources().getConfiguration().uiMode
                        & Configuration.UI_MODE_NIGHT_MASK;
        return dark
                ? chosen == UiModeManager.MODE_NIGHT_YES
                        && applied == Configuration.UI_MODE_NIGHT_YES
                : chosen == UiModeManager.MODE_NIGHT_NO
                        && applied == Configuration.UI_MODE_NIGHT_NO;
    }

    private void stop() {
        requireLight();
        stage = "working";
        await(WAIT_MS, () -> control("Stop") != null);
        stage = "press";
        press("Stop");
        awaitEnd(END_MS);
        stage = "quiet";
        // An app launch that was already under way can take a moment to come to rest.
        SystemClock.sleep(1_500);
        requireQuiet(settings());
    }

    private void takeOver() {
        requireLight();
        String before = touchSettings();
        awaitEnd(END_MS);
        stage = "touched";
        SystemClock.sleep(1_500);
        require(settings().equals(before));
        requireQuiet(before);
    }

    private void requireLight() {
        stage = "setup";
        connect();
        stage = "theme";
        require(isTheme(false));
    }

    /** Touches a still Settings screen once and returns what it showed just before. */
    private String touchSettings() {
        long deadline = SystemClock.elapsedRealtime() + SETTINGS_MS;
        String last = "";
        while (true) {
            stage = "working";
            String shown = settings();
            if (!shown.isEmpty() && shown.equals(last) && control("Stop") != null) {
                stage = "plain_text";
                int[] point = plainPoint();
                // Finding the point takes a moment. The agent may have moved on.
                if (point != null && settings().equals(shown)) {
                    stage = "touch";
                    touch(point[0], point[1]);
                    return shown;
                }
            }
            last = shown;
            require(SystemClock.elapsedRealtime() < deadline);
            SystemClock.sleep(700);
        }
    }

    /** The middle of a label with nothing under it that reacts to touch, or null. */
    private int[] plainPoint() {
        List<AccessibilityNodeInfo> nodes = walk(appRoot(SETTINGS), node -> true);
        for (AccessibilityNodeInfo node : nodes) {
            if (!node.isVisibleToUser() || label(node).isEmpty()) continue;
            Rect area = bounds(node);
            int x = area.centerX();
            int y = area.centerY();
            if (area.contains(x, y)
                    && belongsTo(SETTINGS, rootAt(x, y))
                    && nodes.stream()
                            .noneMatch(other -> reacts(other) && bounds(other).contains(x, y))) {
                return new int[] {x, y};
            }
        }
        // Some Settings builds put the entire title inside the search button.
        // Look for uncovered background above the list instead.
        AccessibilityNodeInfo root = appRoot(SETTINGS);
        if (root == null) return null;
        Rect window = bounds(root);
        int x = window.centerX();
        for (int y = window.top + window.height() / 12; y < window.centerY(); y += 8) {
            int row = y;
            if (nodes.stream().noneMatch(other -> reacts(other) && bounds(other).contains(x, row))
                    && belongsTo(SETTINGS, rootAt(x, row))) return new int[] {x, row};
        }
        return null;
    }

    private static boolean reacts(AccessibilityNodeInfo node) {
        return node.isClickable()
                || node.isLongClickable()
                || node.isContextClickable()
                || node.isCheckable()
                || node.isEditable()
                // A slider moves without being clickable.
                || node.getRangeInfo() != null;
    }

    /** A collapsing title has a description but no text. */
    private static String label(AccessibilityNodeInfo node) {
        String text = text(node);
        return text.isEmpty() ? string(node.getContentDescription()) : text;
    }

    /** Settings may not open, close, scroll or change once the agent has ended. */
    private void requireQuiet(String before) {
        stage = "quiet";
        long deadline = SystemClock.elapsedRealtime() + QUIET_MS;
        while (SystemClock.elapsedRealtime() < deadline) {
            require(control("Stop") == null);
            require(isTheme(false));
            require(settings().equals(before));
            SystemClock.sleep(200);
        }
    }

    /** What Settings shows, or nothing if another app is in front. Never reported. */
    private String settings() {
        StringBuilder shown = new StringBuilder();
        for (AccessibilityNodeInfo node : walk(appRoot(SETTINGS), node -> true)) {
            shown.append('\n')
                    .append(node.getClassName())
                    .append(bounds(node).toShortString())
                    .append(node.isChecked())
                    .append(label(node));
        }
        return shown.toString();
    }
}
