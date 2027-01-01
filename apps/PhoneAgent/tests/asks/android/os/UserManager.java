package android.os;

public final class UserManager {
    public volatile boolean system = true, foreground = true, unlocked = true;

    public boolean isSystemUser() {
        return system;
    }

    public boolean isUserForeground() {
        return foreground;
    }

    public boolean isUserUnlocked() {
        return unlocked;
    }
}
