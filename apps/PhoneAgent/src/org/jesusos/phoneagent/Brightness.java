package org.jesusos.phoneagent;

import android.content.Context;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;

/** Android's linear 1 to 255 scale, not the percentage of its slider. Never changes the mode. */
final class Brightness extends StoredSetting {
    // Android copies the value to the display and back, and gives that 200 ms.
    private static final int SETTLE_MS = 300;

    Brightness(Context context) {
        super(context, UserManager.DISALLOW_CONFIG_BRIGHTNESS);
    }

    @Override
    public SystemControls.Reading read() {
        boolean adaptive =
                stored(Settings.System.SCREEN_BRIGHTNESS_MODE)
                        == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC;
        return new SystemControls.Reading(
                stored(Settings.System.SCREEN_BRIGHTNESS),
                1, // 0 is off.
                255,
                adaptive ? "adaptive" : "manual");
    }

    @Override
    public String set(int value) {
        store(Settings.System.SCREEN_BRIGHTNESS, value);
        SystemClock.sleep(SETTLE_MS);
        return null;
    }
}
