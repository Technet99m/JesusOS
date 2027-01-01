package android.app;

public final class KeyguardManager {
    public volatile boolean locked;

    public boolean isKeyguardLocked() {
        return locked;
    }
}
