package org.jesusos.phoneagent;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.os.UserManager;
import android.provider.Settings;

/** Android allows this for apps in the system image that hold CHANGE_WIFI_STATE. */
final class Wifi extends Radio {
    private final Context context;
    private final WifiManager wifi;

    Wifi(Context context) {
        this.context = context;
        wifi = context.getSystemService(WifiManager.class);
    }

    @Override
    State state() {
        if (wifi == null) throw new UnsupportedOperationException();
        switch (wifi.getWifiState()) {
            case WifiManager.WIFI_STATE_DISABLED:
                return State.OFF;
            case WifiManager.WIFI_STATE_ENABLING:
                return State.TURNING_ON;
            case WifiManager.WIFI_STATE_ENABLED:
                return State.ON;
            case WifiManager.WIFI_STATE_DISABLING:
                return State.TURNING_OFF;
            default:
                throw new IllegalStateException();
        }
    }

    @Override
    public String refusal() {
        if (context.getSystemService(UserManager.class)
                .hasUserRestriction(UserManager.DISALLOW_CHANGE_WIFI_STATE)) return "denied";
        // Only Android Settings may switch Wi-Fi in airplane mode.
        return Settings.Global.getInt(
                                context.getContentResolver(), Settings.Global.AIRPLANE_MODE_ON, 0)
                        != 0
                ? "airplane"
                : null;
    }

    @Override
    @SuppressWarnings("deprecation") // For ordinary apps. System apps may still call it.
    String request(boolean on) {
        return wifi.setWifiEnabled(on) ? null : "refused";
    }
}
