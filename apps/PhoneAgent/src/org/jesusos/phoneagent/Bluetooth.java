package org.jesusos.phoneagent;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.UserManager;

/**
 * Android allows this for apps in the system image once the owner gave them the Nearby devices
 * permission. Reading the state needs no permission.
 */
final class Bluetooth extends Radio {
    private final Context context;

    Bluetooth(Context context) {
        this.context = context;
    }

    private BluetoothAdapter adapter() {
        BluetoothManager manager = context.getSystemService(BluetoothManager.class);
        BluetoothAdapter adapter = manager == null ? null : manager.getAdapter();
        if (adapter == null) throw new UnsupportedOperationException();
        return adapter;
    }

    @Override
    State state() {
        switch (adapter().getState()) {
            case BluetoothAdapter.STATE_OFF:
                return State.OFF;
            case BluetoothAdapter.STATE_TURNING_ON:
                return State.TURNING_ON;
            case BluetoothAdapter.STATE_ON:
                return State.ON;
            case BluetoothAdapter.STATE_TURNING_OFF:
                return State.TURNING_OFF;
            default:
                throw new IllegalStateException();
        }
    }

    @Override
    public String refusal() {
        UserManager users = context.getSystemService(UserManager.class);
        if (users.hasUserRestriction(UserManager.DISALLOW_BLUETOOTH)
                || users.hasUserRestriction(UserManager.DISALLOW_CONFIG_BLUETOOTH)) return "denied";
        return allowed(context) ? null : "needs_consent";
    }

    static boolean allowed(Context context) {
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)
                == PackageManager.PERMISSION_GRANTED;
    }

    @Override
    @SuppressWarnings("deprecation") // For ordinary apps. System apps may still call it.
    String request(boolean on) {
        BluetoothAdapter adapter = adapter();
        return (on ? adapter.enable() : adapter.disable()) ? null : "refused";
    }
}
