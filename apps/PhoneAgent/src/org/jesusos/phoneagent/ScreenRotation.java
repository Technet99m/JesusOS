package org.jesusos.phoneagent;

import android.content.Context;
import android.provider.Settings;

/**
 * The locked rotation in quarter turns from the natural one. Android uses it without auto-rotate.
 */
final class ScreenRotation extends StoredSetting {
    ScreenRotation(Context context) {
        super(context, null);
    }

    @Override
    public SystemControls.Reading read() {
        // A new phone has none stored, and Android then uses the natural rotation.
        int rotation = stored(Settings.System.USER_ROTATION, 0);
        return new SystemControls.Reading(rotation, 0, 3, automatic() ? "automatic" : "locked");
    }

    @Override
    public String refusal() {
        return automatic() ? "automatic" : super.refusal();
    }

    @Override
    public String set(int rotation) {
        store(Settings.System.USER_ROTATION, rotation);
        return null;
    }

    private boolean automatic() {
        return stored(Settings.System.ACCELEROMETER_ROTATION) == 1;
    }
}
