package org.jesusos.phoneagent;

import android.content.Context;
import android.os.BatteryManager;
import android.os.PowerManager;
import java.util.function.Supplier;

/** Battery readings. Android lets only privileged apps switch Battery Saver. */
final class Battery implements SystemControls.Control {
    private final Supplier<SystemControls.Reading> reading;

    private Battery(Supplier<SystemControls.Reading> reading) {
        this.reading = reading;
    }

    static Battery level(Context context) {
        BatteryManager battery = context.getSystemService(BatteryManager.class);
        return new Battery(
                () ->
                        new SystemControls.Reading(
                                battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
                                0,
                                100,
                                battery.isCharging() ? "charging" : "discharging"));
    }

    static Battery saver(Context context) {
        PowerManager power = context.getSystemService(PowerManager.class);
        return new Battery(() -> SystemControls.Reading.onOff(power.isPowerSaveMode()));
    }

    @Override
    public SystemControls.Reading read() {
        return reading.get();
    }

    @Override
    public String refusal() {
        return "read_only";
    }

    @Override
    public String set(int value) {
        return "read_only";
    }
}
