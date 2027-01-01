package android.os;

public final class UserManager {
    public static boolean foreground, unlocked;

    public boolean isUserForeground() {
        return foreground;
    }

    public boolean isUserUnlocked() {
        return unlocked;
    }
}
