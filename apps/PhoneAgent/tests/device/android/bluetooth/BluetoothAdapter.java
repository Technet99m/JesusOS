package android.bluetooth;

import android.os.Radios;
import android.os.State;

/** Follows PermissionChecker in Android 17's Bluetooth module, for an app in the system image. */
public final class BluetoothAdapter {
    public static final int STATE_OFF = 10;
    public static final int STATE_TURNING_ON = 11;
    public static final int STATE_ON = 12;
    public static final int STATE_TURNING_OFF = 13;

    public int getState() {
        return Radios.state("bluetooth");
    }

    public boolean enable() {
        return change(STATE_TURNING_ON, STATE_ON);
    }

    public boolean disable() {
        return change(STATE_TURNING_OFF, STATE_OFF);
    }

    private static boolean change(int moving, int end) {
        if (!State.is("bluetooth_connect")) throw new SecurityException();
        return Radios.change("bluetooth", moving, end);
    }
}
