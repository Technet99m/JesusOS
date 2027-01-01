package android.os;

public final class UserManager {
    public boolean isSystemUser() {
        return true;
    }

    public boolean isUserUnlocked() {
        return true;
    }

    public boolean isUserForeground() {
        return State.is("owner_foreground");
    }
}
