package android.os;

public final class BatteryManager {
    public static final int BATTERY_PROPERTY_CAPACITY = 4;

    public int getIntProperty(int id) {
        if (id != BATTERY_PROPERTY_CAPACITY) throw new AssertionError(id);
        return State.get("battery");
    }

    public boolean isCharging() {
        return State.is("charging");
    }
}
