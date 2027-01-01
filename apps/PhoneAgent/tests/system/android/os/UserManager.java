package android.os;

public class UserManager {
    public static final String DISALLOW_CONFIG_BRIGHTNESS = "no_config_brightness";
    public static final String DISALLOW_ADJUST_VOLUME = "no_adjust_volume";
    public static final String DISALLOW_CONFIG_SCREEN_TIMEOUT = "no_config_screen_timeout";
    public static final String DISALLOW_CHANGE_WIFI_STATE = "no_change_wifi_state";
    public static final String DISALLOW_BLUETOOTH = "no_bluetooth";
    public static final String DISALLOW_CONFIG_BLUETOOTH = "no_config_bluetooth";
    public static boolean foreground;
    public static String restriction;

    public boolean isUserForeground() {
        return foreground;
    }

    public boolean hasUserRestriction(String key) {
        return key.equals(restriction);
    }
}
