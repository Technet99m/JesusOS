package android.content.pm;

import android.os.State;

public class PackageManager {
    public static final int PERMISSION_GRANTED = 0;
    public static final int PERMISSION_DENIED = -1;
    public static final String FEATURE_SENSOR_ACCELEROMETER =
            "android.hardware.sensor.accelerometer";

    public boolean hasSystemFeature(String name) {
        if (!name.equals(FEATURE_SENSOR_ACCELEROMETER)) throw new AssertionError(name);
        return State.is("accelerometer");
    }
}
