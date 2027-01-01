package android.os;

public final class UserManager {
    public static final String DISALLOW_ADJUST_VOLUME = "no_adjust_volume";
    public static final String DISALLOW_CONFIG_BRIGHTNESS = "no_config_brightness";

    public boolean isSystemUser() {
        return true;
    }

    public boolean isUserUnlocked() {
        return true;
    }

    public boolean isUserForeground() {
        return State.is("owner_foreground");
    }

    public boolean hasUserRestriction(String name) {
        return false;
    }
}
