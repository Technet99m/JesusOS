package android.hardware;

import android.os.State;

public final class SensorManager {
    public Sensor getDefaultSensor(int type) {
        if (type != Sensor.TYPE_LIGHT) throw new AssertionError(type);
        return State.is("light_sensor") ? new Sensor() : null;
    }
}
