package android.os;

public class UserManager {
    public static final String DISALLOW_INSTALL_APPS = "install",
            DISALLOW_UNINSTALL_APPS = "uninstall",
            DISALLOW_APPS_CONTROL = "control";
    public static String restriction;

    public boolean hasUserRestriction(String name) {
        return name.equals(restriction);
    }
}
