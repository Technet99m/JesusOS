package org.jesusos.phoneagent;

import android.content.Context;
import android.os.UserManager;
import android.provider.Settings;

/**
 * Seconds without a touch until the screen turns off, in the range that Android Settings offers.
 */
final class ScreenTimeout extends StoredSetting {
    private static final int MIN = 15;
    private static final int MAX = 30 * 60;

    ScreenTimeout(Context context) {
        super(context, UserManager.DISALLOW_CONFIG_SCREEN_TIMEOUT);
    }

    @Override
    public SystemControls.Reading read() {
        int seconds = stored(Settings.System.SCREEN_OFF_TIMEOUT) / 1000;
        // Another tool may have stored a value outside the range. Report it, but never extend it.
        boolean custom = seconds < MIN || seconds > MAX;
        return new SystemControls.Reading(seconds, MIN, MAX, custom ? "custom" : "normal");
    }

    @Override
    public String set(int seconds) {
        store(Settings.System.SCREEN_OFF_TIMEOUT, seconds * 1000);
        return null;
    }
}
