package android.bluetooth;

import android.os.State;

public final class BluetoothManager {
    public BluetoothAdapter getAdapter() {
        return State.is("bluetooth_present") ? new BluetoothAdapter() : null;
    }
}
