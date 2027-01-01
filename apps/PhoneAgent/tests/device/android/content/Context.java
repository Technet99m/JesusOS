package android.content;

import android.Manifest;
import android.app.NotificationManager;
import android.bluetooth.BluetoothManager;
import android.content.pm.PackageManager;
import android.hardware.SensorManager;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.os.State;
import android.os.UserManager;
import android.os.Vibrator;
import java.util.List;

public class Context {
    public ContentResolver getContentResolver() {
        return new ContentResolver();
    }

    public PackageManager getPackageManager() {
        return new PackageManager();
    }

    public int checkSelfPermission(String name) {
        if (!name.equals(Manifest.permission.BLUETOOTH_CONNECT)) throw new AssertionError(name);
        return State.is("bluetooth_connect")
                ? PackageManager.PERMISSION_GRANTED
                : PackageManager.PERMISSION_DENIED;
    }

    /** Null if the phone has no such hardware, as in Android. */
    public <T> T getSystemService(Class<T> type) {
        for (Object service :
                List.of(
                        new AudioManager(),
                        new UserManager(),
                        new NotificationManager(),
                        new BluetoothManager(),
                        new SensorManager(),
                        new DisplayManager(),
                        new BatteryManager(),
                        new PowerManager(),
                        new Vibrator())) if (type.isInstance(service)) return type.cast(service);
        if (type == WifiManager.class) return type.cast(new WifiManager());
        throw new AssertionError(type);
    }
}
