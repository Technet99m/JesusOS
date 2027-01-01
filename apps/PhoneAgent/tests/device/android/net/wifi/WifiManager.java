package android.net.wifi;

import android.os.Radios;
import android.os.State;

/** Follows WifiServiceImpl in Android 17, for an app in the system image. */
public final class WifiManager {
    public static final int WIFI_STATE_DISABLING = 0;
    public static final int WIFI_STATE_DISABLED = 1;
    public static final int WIFI_STATE_ENABLING = 2;
    public static final int WIFI_STATE_ENABLED = 3;
    public static final int WIFI_STATE_UNKNOWN = 4;

    public int getWifiState() {
        return Radios.state("wifi");
    }

    public boolean setWifiEnabled(boolean on) {
        if (State.is("airplane_mode_on")) return false;
        return Radios.change(
                "wifi",
                on ? WIFI_STATE_ENABLING : WIFI_STATE_DISABLING,
                on ? WIFI_STATE_ENABLED : WIFI_STATE_DISABLED);
    }
}
