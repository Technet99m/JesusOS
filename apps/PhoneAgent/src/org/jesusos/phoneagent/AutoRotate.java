package org.jesusos.phoneagent;

import android.content.Context;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.provider.Settings;
import android.view.Display;

/** Whether the screen follows the way the phone is held. */
final class AutoRotate extends StoredSetting {
    AutoRotate(Context context) {
        super(context, null);
    }

    @Override
    public SystemControls.Reading read() {
        if (!context.getPackageManager()
                .hasSystemFeature(PackageManager.FEATURE_SENSOR_ACCELEROMETER))
            throw new UnsupportedOperationException();
        return SystemControls.Reading.onOff(stored(Settings.System.ACCELEROMETER_ROTATION) == 1);
    }

    @Override
    public String set(int on) {
        // Without this the screen would jump to whatever rotation was last locked.
        if (on == 0 && stored(Settings.System.ACCELEROMETER_ROTATION) == 1)
            store(
                    Settings.System.USER_ROTATION,
                    context.getSystemService(DisplayManager.class)
                            .getDisplay(Display.DEFAULT_DISPLAY)
                            .getRotation());
        store(Settings.System.ACCELEROMETER_ROTATION, on);
        return null;
    }
}
