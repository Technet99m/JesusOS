package org.jesusos.phoneagent;

import android.content.Context;
import android.hardware.Sensor;
import android.hardware.SensorManager;
import android.os.UserManager;
import android.provider.Settings;

/** Whether Android adjusts the brightness to the light around the phone. */
final class AdaptiveBrightness extends StoredSetting {
    AdaptiveBrightness(Context context) {
        super(context, UserManager.DISALLOW_CONFIG_BRIGHTNESS);
    }

    @Override
    public SystemControls.Reading read() {
        SensorManager sensors = context.getSystemService(SensorManager.class);
        if (sensors == null || sensors.getDefaultSensor(Sensor.TYPE_LIGHT) == null)
            throw new UnsupportedOperationException();
        return SystemControls.Reading.onOff(
                stored(Settings.System.SCREEN_BRIGHTNESS_MODE)
                        == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC);
    }

    @Override
    public String set(int on) {
        store(
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                on == 1
                        ? Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                        : Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
        return null;
    }
}
