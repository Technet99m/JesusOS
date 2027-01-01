package org.jesusos.phoneagent;

import android.content.ContentResolver;
import android.content.Context;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;

/** Android's linear 1 to 255 scale, not the percentage of its slider. Never changes the mode. */
final class Brightness implements SystemControls.Control {
    // Android copies the value to the display and back, and gives that 200 ms.
    private static final int SETTLE_MS = 300;
    private final Context context;
    private final ContentResolver resolver;
    private final UserManager users;

    Brightness(Context context) {
        this.context = context;
        resolver = context.getContentResolver();
        users = context.getSystemService(UserManager.class);
    }

    @Override
    public int min() {
        return 1; // 0 is off.
    }

    @Override
    public int max() {
        return 255;
    }

    @Override
    public int value() {
        return read(Settings.System.SCREEN_BRIGHTNESS);
    }

    @Override
    public String mode() {
        return read(Settings.System.SCREEN_BRIGHTNESS_MODE)
                        == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                ? "adaptive"
                : "manual";
    }

    @Override
    public String refusal() {
        return !Settings.System.canWrite(context)
                        || users.hasUserRestriction(UserManager.DISALLOW_CONFIG_BRIGHTNESS)
                ? "denied"
                : null;
    }

    @Override
    public void set(int value) {
        Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value);
        SystemClock.sleep(SETTLE_MS);
    }

    private int read(String name) {
        try {
            return Settings.System.getInt(resolver, name);
        } catch (Settings.SettingNotFoundException missing) {
            throw new IllegalStateException(missing);
        }
    }
}
