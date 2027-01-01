package android.os;

public class UserManager {
    public static final String DISALLOW_CONFIG_BRIGHTNESS = "no_config_brightness";
    public static final String DISALLOW_ADJUST_VOLUME = "no_adjust_volume";
    public static boolean foreground;
    public static String restriction;

    public boolean isUserForeground() {
        return foreground;
    }

    public boolean hasUserRestriction(String key) {
        return key.equals(restriction);
    }
}
